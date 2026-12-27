// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.MountRequest;
import org.cryptomator.frontend.fskit.mount.FSKitMountProvider;
import org.cryptomator.frontend.webdav.mount.MacAppleScriptMounter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Brukar ekte macOS-verktøy. Monteringa krev i tillegg TRYGGUSB_MONTER=webdav eller fskit. */
@EnabledOnOs(OS.MAC)
class RealMacTest {

	@TempDir
	Path tmp;

	@Test
	void startupDiskIsNotUsb() throws Exception {
		var result = Commands.system(30).run(null, List.of("/usr/sbin/diskutil", "info", "-plist", "/"));
		assertEquals(0, result.exitCode());
		assertNotNull(Plist.topLevel(result.stdout()).get("DeviceIdentifier"));
		assertTrue(DiskUtilUsbWatcher.parse(Path.of("/"), result.stdout()).isEmpty());
	}

	@Test
	void machineHasAName() {
		assertFalse(new MacPlatform().machineName().isBlank());
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "TRYGGUSB_MONTER", matches = "webdav|fskit")
	void mountsWritesReadsAndUnmounts() throws Exception {
		boolean fskit = System.getenv("TRYGGUSB_MONTER").equals("fskit");
		var mounter = new MacVolumeMounter(fskit ? MacVolumeMounter.Mode.FSKIT : MacVolumeMounter.Mode.WEBDAV, tmp.resolve("synleg"), //
				fskit ? FsKitExtensions.find() : Optional.empty(), new FSKitMountProvider(), new MacAppleScriptMounter());
		Path root = Files.createDirectory(tmp.resolve("rot"));
		Files.writeString(root.resolve("før.txt"), "lese");
		var volume = mounter.mount(new MountRequest(root, "TryggUSB prøve", "test", false));
		try {
			assertEquals("lese", Files.readString(volume.mountPoint().resolve("før.txt")));
			byte[] large = new byte[5_000_000];
			new java.util.Random(1).nextBytes(large);
			Files.write(volume.mountPoint().resolve("stor.bin"), large);
			Files.writeString(volume.mountPoint().resolve("etter.txt"), "skrive");
		} finally {
			volume.close();
		}
		assertEquals("skrive", Files.readString(root.resolve("etter.txt")));
		assertEquals(5_000_000, Files.size(root.resolve("stor.bin")));
	}
}
