// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.PlatformExtras;
import no.tryggusb.core.platform.UsbWatcher;
import no.tryggusb.core.platform.VolumeMounter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Inngangen til Mac-delen. Kjernen finn han med ServiceLoader. */
public final class MacPlatform implements Platform {

	static final String HELPER_PROPERTY = "tryggusb.keyHelper";

	private MachineKeyProvider keys;
	private VolumeMounter mounter;
	private PlatformExtras extras;

	@Override
	public String id() {
		return "macos";
	}

	@Override
	public boolean isSupported() {
		return System.getProperty("os.name", "").startsWith("Mac");
	}

	@Override
	public String machineName() {
		try {
			var result = Commands.system(5).run(null, List.of("/usr/sbin/scutil", "--get", "ComputerName"));
			String name = new String(result.stdout(), StandardCharsets.UTF_8).strip();
			if (result.exitCode() == 0 && !name.isEmpty()) {
				return name;
			}
		} catch (IOException e) {
			// bruk standardnamnet
		}
		return "Mac";
	}

	@Override
	public Path stateDirectory() {
		return Path.of(System.getProperty("user.home"), "Library", "Application Support", "TryggUSB");
	}

	@Override
	public synchronized MachineKeyProvider machineKeys() {
		if (keys == null) {
			keys = new HelperKeyProvider(helperPath());
		}
		return keys;
	}

	@Override
	public synchronized VolumeMounter mounter() {
		if (mounter == null) {
			mounter = new MacVolumeMounter();
		}
		return mounter;
	}

	@Override
	public UsbWatcher usbWatcher() {
		return new DiskUtilUsbWatcher();
	}

	@Override
	public synchronized Optional<PlatformExtras> extras() {
		if (extras == null) {
			extras = new MacExtras();
		}
		return Optional.of(extras);
	}

	private static Path helperPath() {
		String configured = System.getProperty(HELPER_PROPERTY);
		if (configured != null) {
			return Path.of(configured);
		}
		// Utanfor appen finst ikkje hjelparen. isAvailable() svarar då nei.
		return appContents().map(contents -> contents.resolve("Helpers/trygg-nokkel")).orElse(Path.of("/ikkje-funnen/trygg-nokkel"));
	}

	/** Contents-mappa i TryggUSB.app, når programmet køyrer frå appen. jpackage set eigenskapen til startprogrammet. */
	static Optional<Path> appContents() {
		return Optional.ofNullable(System.getProperty("jpackage.app-path")) //
				.map(launcher -> Path.of(launcher).toAbsolutePath().getParent().getParent());
	}
}
