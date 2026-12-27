// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Ser etter nye volum i /Volumes og spør diskutil om dei er kopla til med USB.
 * <p>
 * Å lista /Volumes er billeg. diskutil blir berre køyrd når eit volum er nytt.
 */
final class DiskUtilUsbWatcher implements UsbWatcher {

	private static final System.Logger LOG = System.getLogger(DiskUtilUsbWatcher.class.getName());
	private static final int MAX_ATTEMPTS = 5;

	/** Eit monteringspunkt. device skil to diskar som får same namn etter kvarandre. */
	record MountKey(Path path, Object device) {
	}

	private final Path volumesDir;
	private final Commands commands;
	private final long intervalMillis;
	private final Map<MountKey, Optional<UsbVolume>> known = new HashMap<>();
	private final Map<MountKey, Integer> attempts = new HashMap<>();
	private ScheduledExecutorService executor;

	DiskUtilUsbWatcher() {
		this(Path.of("/Volumes"), Commands.system(15), 1500);
	}

	DiskUtilUsbWatcher(Path volumesDir, Commands commands, long intervalMillis) {
		this.volumesDir = volumesDir;
		this.commands = commands;
		this.intervalMillis = intervalMillis;
	}

	@Override
	public synchronized void start(Listener listener) {
		if (executor != null) {
			throw new IllegalStateException("start() kan berre kallast éin gong");
		}
		executor = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("usb-watcher").factory());
		executor.scheduleWithFixedDelay(() -> {
			try {
				poll(listener);
			} catch (RuntimeException e) {
				LOG.log(System.Logger.Level.WARNING, "USB-sjekken feila", e);
			}
		}, 0, intervalMillis, TimeUnit.MILLISECONDS);
	}

	void poll(Listener listener) {
		var now = new HashSet<MountKey>();
		try (var entries = Files.newDirectoryStream(volumesDir)) {
			for (Path entry : entries) {
				// Oppstartsdisken ligg i /Volumes som symbolsk lenkje.
				if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
					deviceOf(entry).ifPresent(device -> now.add(new MountKey(entry, device)));
				}
			}
		} catch (IOException e) {
			// Utan sikker liste skal ingen einingar meldast borte.
			LOG.log(System.Logger.Level.WARNING, "Fekk ikkje lese " + volumesDir);
			return;
		}

		for (var key : List.copyOf(known.keySet())) {
			if (!now.contains(key)) {
				known.remove(key).ifPresent(volume -> notify(() -> listener.detached(volume)));
			}
		}
		attempts.keySet().retainAll(now);
		for (var key : now) {
			if (!known.containsKey(key)) {
				inspect(key, listener);
			}
		}
	}

	private void inspect(MountKey key, Listener listener) {
		try {
			var volume = lookUp(key.path());
			known.put(key, volume);
			attempts.remove(key);
			volume.ifPresent(v -> notify(() -> listener.attached(v)));
		} catch (IOException e) {
			// diskutil kan svara med feil rett etter tilkopling. Prøv nokre gonger før volumet blir ignorert.
			if (attempts.merge(key, 1, Integer::sum) >= MAX_ATTEMPTS) {
				attempts.remove(key);
				known.put(key, Optional.empty());
			}
		}
	}

	private Optional<UsbVolume> lookUp(Path path) throws IOException {
		var result = commands.run(null, List.of("/usr/sbin/diskutil", "info", "-plist", path.toString()));
		if (result.exitCode() != 0) {
			throw new IOException("diskutil svara med feil");
		}
		return parse(path, result.stdout());
	}

	static Optional<UsbVolume> parse(Path path, byte[] plist) throws IOException {
		Map<String, String> info = Plist.topLevel(plist);
		String device = info.get("DeviceIdentifier");
		if (device == null || !"USB".equals(info.get("BusProtocol")) || "true".equals(info.get("Internal"))) {
			return Optional.empty();
		}
		// diskutil følgjer stien til volumet han ligg på. Er det eit anna volum, er path berre ei vanleg mappe.
		String mountPoint = info.get("MountPoint");
		if (mountPoint == null || !nfc(mountPoint).equals(nfc(path.toString()))) {
			return Optional.empty();
		}
		String label = info.getOrDefault("VolumeName", "");
		return Optional.of(new UsbVolume(device, path, label.isBlank() ? path.getFileName().toString() : label));
	}

	/** macOS kan skriva «å» på to måtar. */
	private static String nfc(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFC);
	}

	private static Optional<Object> deviceOf(Path path) {
		try {
			return Optional.of(Files.getAttribute(path, "unix:dev", LinkOption.NOFOLLOW_LINKS));
		} catch (IOException e) {
			return Optional.empty();
		}
	}

	/** Ein feil i lyttaren skal ikkje stoppa overvakinga. */
	private static void notify(Runnable call) {
		try {
			call.run();
		} catch (RuntimeException e) {
			LOG.log(System.Logger.Level.WARNING, "Lyttaren for USB-einingar feila", e);
		}
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
		}
	}
}
