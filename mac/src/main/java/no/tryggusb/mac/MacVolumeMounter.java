// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.VolumeMounter;
import org.cryptomator.frontend.fskit.mount.FSKitMountProvider;
import org.cryptomator.frontend.webdav.mount.MacAppleScriptMounter;
import org.cryptomator.integrations.mount.Mount;
import org.cryptomator.integrations.mount.MountFailedException;
import org.cryptomator.integrations.mount.MountService;
import org.cryptomator.integrations.mount.Mountpoint;
import org.cryptomator.integrations.mount.UnmountFailedException;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Monterer med FSKit når eit tillegg finst, elles med WebDAV, som er innebygd i macOS.
 * <p>
 * Systemeigenskapen {@code tryggusb.mount} kan vera {@code auto} (standard), {@code fskit} eller {@code webdav}.
 */
final class MacVolumeMounter implements VolumeMounter {

	private static final System.Logger LOG = System.getLogger(MacVolumeMounter.class.getName());
	private static final String FS_TYPE_PROPERTY = "org.cryptomator.frontend.fskit.fsType";
	/** Eigen port, så ein open Cryptomator med WebDAV (42427) ikkje kjem i vegen. */
	private static final int WEBDAV_PORT = 42437;

	enum Mode {AUTO, FSKIT, WEBDAV}

	private final Mode mode;
	private final Path mountRoot;
	private final Optional<String> fsType;
	private final MountService fskit;
	private final MountService webdav;

	MacVolumeMounter() {
		this(configuredMode(), Path.of(System.getProperty("user.home"), "TryggUSB"), FsKitExtensions.find(), new FSKitMountProvider(), new MacAppleScriptMounter());
	}

	MacVolumeMounter(Mode mode, Path mountRoot, Optional<String> fsType, MountService fskit, MountService webdav) {
		this.mode = mode;
		this.mountRoot = mountRoot;
		this.fsType = fsType;
		this.fskit = fskit;
		this.webdav = webdav;
	}

	static Mode configuredMode() {
		return switch (System.getProperty("tryggusb.mount", "auto")) {
			case "fskit" -> Mode.FSKIT;
			case "webdav" -> Mode.WEBDAV;
			default -> Mode.AUTO;
		};
	}

	@Override
	public boolean isAvailable() {
		return mode != Mode.FSKIT || fsType.isPresent();
	}

	@Override
	public String unavailableReason() {
		return isAvailable() ? "" : "FSKit-tillegget manglar. Installer Cryptomator 1.20 eller nyare, eller bruk WebDAV.";
	}

	@Override
	public MountedVolume mount(MountRequest request) throws MountException {
		if (mode != Mode.WEBDAV && fsType.isPresent()) {
			try {
				return mountFsKit(request, fsType.get());
			} catch (MountException e) {
				if (mode == Mode.FSKIT) {
					throw e;
				}
				LOG.log(System.Logger.Level.WARNING, "FSKit verka ikkje, prøver WebDAV: " + e.getMessage());
			}
		}
		if (mode == Mode.FSKIT) {
			throw new MountException(unavailableReason());
		}
		return mountWebDav(request);
	}

	private MountedVolume mountFsKit(MountRequest request, String type) throws MountException {
		System.setProperty(FS_TYPE_PROPERTY, type);
		Path mountPoint;
		try {
			mountPoint = createMountPoint(mountRoot, request.volumeName());
		} catch (IOException e) {
			throw new MountException("Fekk ikkje laga mappa der disken skal visast", e);
		}
		try {
			Mount mount = fskit.forFileSystem(request.root()) //
					.setMountpoint(mountPoint) //
					.setVolumeName(displayName(request.volumeName())) //
					.setReadOnly(request.readOnly()) //
					.mount();
			return new Mounted(mount, mountPoint, mountPoint);
		} catch (MountFailedException | RuntimeException e) {
			deleteIfEmpty(mountPoint);
			throw new MountException("FSKit klarte ikkje å visa disken: " + e.getMessage(), e);
		}
	}

	private MountedVolume mountWebDav(MountRequest request) throws MountException {
		if (request.readOnly()) {
			// WebDAV-delen kan ikkje sperra for skriving sjølv. Kjernen må gi eit skriveverna filsystem.
			if (!request.root().getFileSystem().isReadOnly()) {
				throw new MountException("Skriveverna opning krev eit skriveverna filsystem");
			}
		}
		// Alle på maskina kan nå 127.0.0.1. Ein tilfeldig del i adressa gjer henne vanskeleg å gjetta.
		byte[] secret = new byte[16];
		new SecureRandom().nextBytes(secret);
		MountFailedException lastFailure = null;
		for (int port : List.of(WEBDAV_PORT, 0)) {
			try {
				Mount mount = webdav.forFileSystem(request.root()) //
						.setLoopbackPort(port) //
						.setVolumeId(HexFormat.of().formatHex(secret)) //
						.setVolumeName(displayName(request.volumeName())) //
						.mount();
				Path path = switch (mount.getMountpoint()) {
					case Mountpoint.WithPath p -> p.path();
					case Mountpoint.WithUri u -> throw new MountException("WebDAV gav ikkje ein sti til disken: " + u.uri().getScheme());
				};
				return new Mounted(mount, path, null);
			} catch (MountFailedException e) {
				lastFailure = e;
				if (!isPortTrouble(e)) {
					break;
				}
			} catch (RuntimeException e) {
				throw new MountException("WebDAV klarte ikkje å visa disken", e);
			}
		}
		throw new MountException("WebDAV klarte ikkje å visa disken: " + lastFailure.getMessage(), lastFailure);
	}

	private static boolean isPortTrouble(Throwable e) {
		for (; e != null; e = e.getCause()) {
			if (e instanceof java.net.BindException) {
				return true;
			}
		}
		return false;
	}

	/** Namnet kjem frå USB-eininga og er upåliteleg. Berre bokstavar, tal og nokre få teikn blir med. */
	static String displayName(String name) {
		String cleaned = name == null ? "" : name.replaceAll("[^\\p{L}\\p{N} ._-]", "").strip().replaceAll("^\\.+", "");
		int end = cleaned.offsetByCodePoints(0, Math.min(40, cleaned.codePointCount(0, cleaned.length())));
		cleaned = cleaned.substring(0, end).strip();
		return cleaned.isEmpty() ? "TryggUSB" : cleaned;
	}

	static Path createMountPoint(Path root, String volumeName) throws IOException {
		Files.createDirectories(root);
		String base = displayName(volumeName);
		for (int i = 1; i < 100; i++) {
			Path candidate = root.resolve(i == 1 ? base : base + " " + i);
			try {
				return Files.createDirectory(candidate);
			} catch (FileAlreadyExistsException e) {
				// Kan vera i bruk, eller liggja att etter ein krasj. Ta neste namn.
			}
		}
		throw new IOException("For mange mapper i " + root);
	}

	private static void deleteIfEmpty(Path directory) {
		try {
			Files.deleteIfExists(directory); // slettar aldri ei mappe med innhald
		} catch (IOException e) {
			LOG.log(System.Logger.Level.INFO, "Lèt monteringsmappa liggja, ho er ikkje tom eller er i bruk");
		}
	}

	private static final class Mounted implements MountedVolume {

		private final Mount mount;
		private final Path path;
		private final Path ownDirectory;
		private boolean done;

		Mounted(Mount mount, Path path, Path ownDirectory) {
			this.mount = mount;
			this.path = path;
			this.ownDirectory = ownDirectory;
		}

		@Override
		public Path mountPoint() {
			return path;
		}

		@Override
		public synchronized void unmount() throws MountException {
			if (done) {
				return;
			}
			try {
				mount.unmount();
			} catch (UnmountFailedException e) {
				throw new MountException("Disken er i bruk. Lukk filer og program som brukar han, og prøv att.", e);
			}
			finish();
		}

		@Override
		public synchronized void unmountForced() throws MountException {
			if (done) {
				return;
			}
			try {
				mount.unmountForced();
			} catch (UnmountFailedException e) {
				throw new MountException("Fekk ikkje kopla frå disken", e);
			}
			finish();
		}

		private void finish() {
			done = true;
			try {
				mount.close();
			} catch (UnmountFailedException | IOException e) {
				LOG.log(System.Logger.Level.WARNING, "Opprydding etter fråkopling feila", e);
			}
			if (ownDirectory != null) {
				deleteIfEmpty(ownDirectory);
			}
		}

		@Override
		public void close() {
			try {
				unmount();
				return;
			} catch (MountException e) {
				LOG.log(System.Logger.Level.INFO, "Vanleg fråkopling gjekk ikkje, tvingar");
			}
			try {
				unmountForced();
			} catch (MountException e) {
				LOG.log(System.Logger.Level.ERROR, "Disken vart ikkje kopla frå", e);
			}
		}
	}
}
