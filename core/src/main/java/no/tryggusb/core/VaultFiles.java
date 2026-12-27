// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.TryggUsbException.Code;
import org.cryptomator.cryptofs.CryptoFileSystem;
import org.cryptomator.cryptofs.CryptoFileSystemProperties;
import org.cryptomator.cryptofs.CryptoFileSystemProperties.FileSystemFlags;
import org.cryptomator.cryptofs.CryptoFileSystemProvider;
import org.cryptomator.cryptofs.VaultConfig;
import org.cryptomator.cryptofs.VaultConfigLoadException;
import org.cryptomator.cryptofs.event.FilesystemEvent;
import org.cryptomator.cryptolib.api.CryptorProvider;
import org.cryptomator.cryptolib.api.Masterkey;
import org.cryptomator.cryptolib.api.MasterkeyLoader;
import org.cryptomator.cryptolib.api.MasterkeyLoadingFailedException;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Alt som har med Cryptomator-kvelven å gjera: oppretting, opning, kopiering og sletting. */
final class VaultFiles {

	private static final URI KEY_ID = URI.create("tryggusb:tilgang");
	private static final String CONFIG = "vault.cryptomator";
	private static final int FORMAT = 8;
	private static final int BUFFER = 1024 * 1024;

	interface Progress {
		void update(long done, long total);
	}

	private VaultFiles() {
	}

	private static CryptoFileSystemProperties properties(byte[] masterkey, boolean readOnly, Consumer<FilesystemEvent> events) {
		MasterkeyLoader loader = id -> {
			if (!KEY_ID.equals(id)) {
				throw new MasterkeyLoadingFailedException("Uventa nøkkel-ID");
			}
			return toMasterkey(masterkey);
		};
		return CryptoFileSystemProperties.cryptoFileSystemProperties() //
				.withKeyLoader(loader) //
				.withCipherCombo(CryptorProvider.Scheme.SIV_GCM) //
				.withVaultConfigFilename(CONFIG) //
				.withFilesystemEventConsumer(events) //
				.withFlags(readOnly ? new FileSystemFlags[]{FileSystemFlags.READONLY} : new FileSystemFlags[0]) //
				.build();
	}

	/** Masterkey tek sin eigen kopi og overskriv han når filsystemet blir lukka. */
	private static Masterkey toMasterkey(byte[] raw) {
		return new Masterkey(raw);
	}

	/** Lagar ein tom kvelv i ei ny mappe. */
	static void create(Path vault, byte[] masterkey) throws IOException {
		Files.createDirectory(vault);
		CryptoFileSystemProvider.initialize(vault, properties(masterkey, false, e -> {}), KEY_ID);
		syncTree(vault);
	}

	static CryptoFileSystem open(Path vault, byte[] masterkey, boolean readOnly) throws IOException, TryggUsbException {
		return open(vault, masterkey, readOnly, e -> {});
	}

	private static CryptoFileSystem open(Path vault, byte[] masterkey, boolean readOnly, Consumer<FilesystemEvent> events) throws IOException, TryggUsbException {
		var properties = properties(masterkey, readOnly, events);
		try {
			if (!Files.isDirectory(vault, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(vault.resolve(CONFIG), LinkOption.NOFOLLOW_LINKS) //
					|| Files.size(vault.resolve(CONFIG)) > 64 * 1024) {
				throw new TryggUsbException(Code.DAMAGED, "Mappa med dei krypterte filene manglar eller er øydelagd.");
			}
			var token = Files.readString(vault.resolve(CONFIG), StandardCharsets.US_ASCII);
			// signaturen blir kontrollert her, før vi stolar på chiffervalet
			var config = VaultConfig.load(token, id -> toMasterkey(masterkey), FORMAT);
			if (config.getCipherCombo() != CryptorProvider.Scheme.SIV_GCM) {
				throw new TryggUsbException(Code.DAMAGED, "Kvelven brukar eit krypteringsval som TryggUSB ikkje godtek.");
			}
			return CryptoFileSystemProvider.newFileSystem(vault, properties);
		} catch (VaultConfigLoadException | MasterkeyLoadingFailedException | IllegalArgumentException e) {
			throw new TryggUsbException(Code.DAMAGED, "Kvelven er endra eller øydelagd, og blir ikkje opna.", e);
		} catch (FileSystemAlreadyExistsException e) {
			throw new TryggUsbException(Code.IN_USE, "USB-eininga er alt open.", e);
		}
	}

	/** Plassen kvelven tek på eininga, runda opp til heile blokker. */
	static long sizeOnDisk(Path vault) throws IOException {
		long block;
		try {
			block = Math.clamp(Files.getFileStore(vault).getBlockSize(), 4096, 1024 * 1024);
		} catch (UnsupportedOperationException e) {
			block = 128 * 1024;
		}
		long blockSize = block;
		var sum = new long[1];
		Files.walkFileTree(vault, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				sum[0] += blockSize;
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				sum[0] += (attrs.size() + blockSize - 1) / blockSize * blockSize;
				return FileVisitResult.CONTINUE;
			}
		});
		return sum[0];
	}

	private record Item(String path, byte kind, FileTime modified, byte[] sha256, String linkTarget) {
		static final byte DIR = 0;
		static final byte FILE = 1;
		static final byte LINK = 2;
	}

	/** Kjelda let seg ikkje lesa. Den gamle kvelven må då ikkje slettast. */
	private static final class SourceException extends IOException {
		SourceException(IOException cause) {
			super(cause);
		}
	}

	/**
	 * Kopierer alt frå éin kvelv til ein annan med ny nøkkel, og les deretter kopien attende og samanliknar.
	 * Kastar DAMAGED dersom noko i den gamle kvelven ikkje let seg lesa.
	 */
	static void copyAndVerify(Path fromVault, byte[] fromKey, Path toVault, byte[] toKey, Progress progress) throws IOException, TryggUsbException {
		var damaged = new AtomicInteger();
		var items = new ArrayList<Item>();
		try (var from = open(fromVault, fromKey, true, e -> damaged.incrementAndGet())) {
			long total = 2 * countFiles(from.getPath("/"));
			var done = new long[1];
			try (var to = open(toVault, toKey, false)) {
				copyTree(from.getPath("/"), to.getPath("/"), items, () -> progress.update(++done[0], total));
			}
			if (damaged.get() > 0) {
				throw new TryggUsbException(Code.DAMAGED, "Nokre filer på USB-eininga er øydelagde og let seg ikkje lesa. Nøkkelen er ikkje bytt.");
			}
			syncTree(toVault);
			try (var to = open(toVault, toKey, true)) {
				verifyTree(to.getPath("/"), items, () -> progress.update(++done[0], total));
			}
		} catch (SourceException e) {
			if (Files.exists(fromVault.resolve(CONFIG))) {
				throw new TryggUsbException(Code.DAMAGED, "Ei fil på USB-eininga er øydelagd og let seg ikkje lesa. Nøkkelen er ikkje bytt.", e);
			}
			throw e;
		}
	}

	private static long countFiles(Path root) throws IOException {
		var count = new long[1];
		try {
			Files.walkFileTree(root, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					count[0]++;
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException e) {
			throw new SourceException(e);
		}
		return count[0];
	}

	private static void copyTree(Path fromRoot, Path toRoot, List<Item> items, Runnable step) throws IOException {
		record Pending(Path from, Path to) {
		}
		var queue = new ArrayDeque<Pending>();
		queue.add(new Pending(fromRoot, toRoot));
		while (!queue.isEmpty()) {
			var dir = queue.pop();
			var children = new ArrayList<Path>();
			try (var stream = Files.newDirectoryStream(dir.from())) {
				stream.forEach(children::add);
			} catch (IOException | java.nio.file.DirectoryIteratorException e) {
				throw new SourceException(e instanceof IOException io ? io : ((java.nio.file.DirectoryIteratorException) e).getCause());
			}
			for (var from : children) {
				var to = dir.to().resolve(from.getFileName().toString());
				BasicFileAttributes attrs;
				try {
					attrs = Files.readAttributes(from, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				} catch (IOException e) {
					throw new SourceException(e);
				}
				if (attrs.isSymbolicLink()) {
					Path target;
					try {
						target = Files.readSymbolicLink(from);
					} catch (IOException e) {
						throw new SourceException(e);
					}
					Files.createSymbolicLink(to, to.getFileSystem().getPath(target.toString()));
					items.add(new Item(to.toString(), Item.LINK, null, null, target.toString()));
					step.run();
				} else if (attrs.isDirectory()) {
					Files.createDirectory(to);
					items.add(new Item(to.toString(), Item.DIR, attrs.lastModifiedTime(), null, null));
					queue.push(new Pending(from, to));
				} else {
					var hash = copyFile(from, to);
					setTime(to, attrs.lastModifiedTime());
					items.add(new Item(to.toString(), Item.FILE, attrs.lastModifiedTime(), hash, null));
					step.run();
				}
			}
		}
		// mappetidene til slutt, for kopieringa endrar dei
		for (var item : items) {
			if (item.kind() == Item.DIR) {
				setTime(toRoot.getFileSystem().getPath(item.path()), item.modified());
			}
		}
	}

	private static void setTime(Path path, FileTime time) throws IOException {
		Files.getFileAttributeView(path, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).setTimes(time, null, null);
	}

	private static byte[] copyFile(Path from, Path to) throws IOException {
		var digest = sha256();
		var buffer = ByteBuffer.allocate(BUFFER);
		try (var in = openSource(from); //
			 var out = FileChannel.open(to, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			while (true) {
				buffer.clear();
				try {
					if (in.read(buffer) < 0) {
						break;
					}
				} catch (IOException e) {
					throw new SourceException(e);
				}
				buffer.flip();
				digest.update(buffer.duplicate());
				while (buffer.hasRemaining()) {
					out.write(buffer);
				}
			}
		} finally {
			Arrays.fill(buffer.array(), (byte) 0);
		}
		return digest.digest();
	}

	/**
	 * Tvingar heile kvelven ut til eininga. Må skje før tilgangsfila peikar på han og den gamle blir sletta.
	 * Tek med dei små filene som cryptofs lagar sjølv, ikkje berre filene våre.
	 */
	private static void syncTree(Path vault) throws IOException {
		Files.walkFileTree(vault, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				if (attrs.isRegularFile()) {
					try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
						channel.force(true);
					}
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
				if (e != null) {
					throw e;
				}
				AccessStore.syncDirectory(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private static FileChannel openSource(Path from) throws IOException {
		try {
			return FileChannel.open(from, StandardOpenOption.READ);
		} catch (IOException e) {
			throw new SourceException(e);
		}
	}

	private static void verifyTree(Path root, List<Item> items, Runnable step) throws IOException {
		var fs = root.getFileSystem();
		for (var item : items) {
			var path = fs.getPath(item.path());
			var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			boolean ok = switch (item.kind()) {
				case Item.DIR -> attrs.isDirectory();
				case Item.LINK -> attrs.isSymbolicLink() && Files.readSymbolicLink(path).toString().equals(item.linkTarget());
				default -> attrs.isRegularFile() && Arrays.equals(hash(path), item.sha256());
			};
			if (!ok) {
				throw new IOException("Kopien er ikkje lik originalen");
			}
			if (item.kind() != Item.DIR) {
				step.run();
			}
		}
		var count = new long[1];
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				count[0] += dir.equals(root) ? 0 : 1;
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				count[0]++;
				return FileVisitResult.CONTINUE;
			}
		});
		if (count[0] != items.size()) {
			throw new IOException("Kopien har feil tal på filer");
		}
	}

	private static byte[] hash(Path file) throws IOException {
		var digest = sha256();
		var buffer = ByteBuffer.allocate(BUFFER);
		try (var in = FileChannel.open(file, StandardOpenOption.READ)) {
			while (in.read(buffer.clear()) >= 0) {
				digest.update(buffer.flip());
			}
		} finally {
			Arrays.fill(buffer.array(), (byte) 0);
		}
		return digest.digest();
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Slettar ei kvelvmappe utan å følgja symbolske lenkjer. Ingen feil dersom ho manglar. */
	static void delete(Path vault) throws IOException {
		if (!AccessContent.VAULT_DIR.matcher(vault.getFileName().toString()).matches()) {
			throw new IllegalArgumentException("Ikkje ei kvelvmappe");
		}
		if (!Files.exists(vault, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		Files.walkFileTree(vault, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
				// macOS slettar sjølv ._-filer saman med hovudfila på exFAT
				if (e instanceof NoSuchFileException) {
					return FileVisitResult.CONTINUE;
				}
				throw e;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
				if (e != null) {
					throw e;
				}
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
