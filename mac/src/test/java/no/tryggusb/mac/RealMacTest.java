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
import java.nio.file.StandardCopyOption;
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
		var random = new java.util.Random(1);
		byte[] large = new byte[5_000_000];
		byte[] replacement = new byte[3_000_001];
		random.nextBytes(large);
		random.nextBytes(replacement);
		try (var vault = TestVault.create(tmp.resolve("kvelv"))) {
			Path root = vault.getPath("/");
			Files.writeString(root.resolve("før.txt"), "lese");
			var volume = mounter.mount(new MountRequest(root, "TryggUSB prøve", "test", false));
			try {
				Path disk = volume.mountPoint();
				assertEquals("lese", Files.readString(disk.resolve("før.txt")));
				Files.write(disk.resolve("stor.bin"), large);
				Files.writeString(disk.resolve("etter.txt"), "skrive");
				Files.writeString(disk.resolve("slett.txt"), "bort");
				Files.delete(disk.resolve("slett.txt"));

				// Slik lagrar Word og mange andre program: ny fil ved sida av, og så byte.
				Files.write(disk.resolve("ny.tmp"), replacement);
				Files.move(disk.resolve("ny.tmp"), disk.resolve("stor.bin"), StandardCopyOption.REPLACE_EXISTING);
				assertFalse(Files.exists(disk.resolve("ny.tmp")));
				assertArrayEquals(replacement, Files.readAllBytes(disk.resolve("stor.bin")), "byte av fil, lese gjennom disken");

				Files.createDirectory(disk.resolve("mappe"));
				Files.writeString(disk.resolve("mappe/inni.txt"), "inni");
				Files.move(disk.resolve("mappe"), disk.resolve("omdøypt"));
			} finally {
				volume.close();
			}
			assertEquals("skrive", Files.readString(root.resolve("etter.txt")));
			assertFalse(Files.exists(root.resolve("slett.txt")));
			assertFalse(Files.exists(root.resolve("ny.tmp")));
			assertArrayEquals(replacement, Files.readAllBytes(root.resolve("stor.bin")), "byte av fil, lese etter fråkopling");
			assertEquals("inni", Files.readString(root.resolve("omdøypt/inni.txt")));
		}
	}
}
