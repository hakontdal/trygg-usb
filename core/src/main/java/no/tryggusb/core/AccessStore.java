// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Les og skriv dei to kopiane av tilgangsfila. Det finst alltid minst éi gyldig fil,
 * også når straumen går midt i ei skriving. Sjå docs/nokkeldesign.md punkt 7.
 */
final class AccessStore {

	static final String MAIN = "access.tryggusb";
	static final String BACKUP = "access.tryggusb.bak";

	/** Éi av filene. {@code data} er null når fila manglar, {@code jwe} når ho er ugyldig. */
	record Slot(byte[] data, Jwe jwe) {
	}

	private final Path dir;
	private final Runnable step;

	/** @param step blir kalla mellom kvart delsteg. Testane brukar det til å simulera straumbrot */
	AccessStore(Path dir, Runnable step) {
		this.dir = dir;
		this.step = step;
	}

	boolean exists() {
		return Files.isRegularFile(dir.resolve(MAIN), LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(dir.resolve(BACKUP), LinkOption.NOFOLLOW_LINKS);
	}

	Slot readMain() throws IOException {
		return read(MAIN);
	}

	Slot readBackup() throws IOException {
		return read(BACKUP);
	}

	private Slot read(String name) throws IOException {
		var file = dir.resolve(name);
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			return new Slot(null, null);
		}
		byte[] data;
		try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			data = in.readNBytes(Jwe.MAX_FILE_SIZE + 1);
		}
		try {
			return new Slot(data, Jwe.parse(data));
		} catch (Jwe.JweException e) {
			return new Slot(data, null);
		}
	}

	/** Skriv .bak først og hovudfila etterpå. Feilar .bak, er hovudfila urørt. */
	void writeBoth(byte[] data) throws IOException {
		write(BACKUP, data);
		write(MAIN, data);
	}

	void writeMain(byte[] data) throws IOException {
		write(MAIN, data);
	}

	void writeBackup(byte[] data) throws IOException {
		write(BACKUP, data);
	}

	private void write(String name, byte[] data) throws IOException {
		var target = dir.resolve(name);
		var temp = dir.resolve(name + ".tmp");
		step.run();
		writeSynced(temp, data);
		step.run();
		verify(temp, data);
		moveInto(temp, target);
		step.run();
		try (var channel = FileChannel.open(target, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
			channel.force(true); // Windows kan ikkje tvinga mapper til disk, men dette tek med namnebytet på fila
		}
		syncDirectory(dir);
		verify(target, data);
	}

	private static void verify(Path file, byte[] expected) throws IOException {
		if (!Arrays.equals(Files.readAllBytes(file), expected)) {
			throw new IOException("Fila vart ikkje skriven rett til USB-eininga");
		}
	}

	static void writeSynced(Path file, byte[] data) throws IOException {
		try (var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
			var buffer = ByteBuffer.wrap(data);
			while (buffer.hasRemaining()) {
				channel.write(buffer);
			}
			channel.force(true);
		}
	}

	static void moveInto(Path from, Path to) throws IOException {
		try {
			Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/** Windows kan ikkje opna mapper på denne måten. Der er dette ein tom operasjon. */
	static void syncDirectory(Path dir) {
		try (var channel = FileChannel.open(dir, StandardOpenOption.READ)) {
			channel.force(true);
		} catch (IOException e) {
			// ikkje støtta på alle filsystem
		}
	}
}
