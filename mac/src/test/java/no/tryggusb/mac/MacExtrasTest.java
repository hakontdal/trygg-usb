// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.UsbVolume;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class MacExtrasTest {

	@TempDir
	Path tmp;

	@Test
	void autostartWritesAndRemovesAValidPlist() throws Exception {
		Path agent = tmp.resolve("LaunchAgents/no.tryggusb.app.plist");
		var extras = new MacExtras(agent, Optional.of(Path.of("/Applications/A & B.app/Contents/MacOS/TryggUSB")), null, 0);
		extras.setAutostart(true);
		assertTrue(extras.autostartEnabled());
		assertEquals("no.tryggusb.app", Plist.topLevel(Files.readAllBytes(agent)).get("Label"));
		assertTrue(Files.readString(agent).contains("/Applications/A &amp; B.app"));
		extras.setAutostart(false);
		assertFalse(extras.autostartEnabled());
	}

	@Test
	void oldAutostartFileIsUpdatedButNeverCreated() throws Exception {
		Path agent = tmp.resolve("no.tryggusb.app.plist");
		var extras = new MacExtras(agent, Optional.of(Path.of("/Applications/TryggUSB.app/Contents/MacOS/TryggUSB")), null, 0);
		extras.refreshAutostart();
		assertFalse(Files.exists(agent));
		Files.writeString(agent, "<string>/usr/bin/open</string>");
		extras.refreshAutostart();
		assertFalse(Files.readString(agent).contains("/usr/bin/open"));
		assertTrue(Files.readString(agent).contains("Contents/MacOS/TryggUSB"));
	}

	@Test
	void ejectTriesAgainWhenBrieflyBusy() throws Exception {
		int[] calls = {0};
		var extras = new MacExtras(tmp, Optional.empty(), (in, cmd) -> new Commands.Result(++calls[0] < 3 ? 1 : 0, new byte[0], ""), 0);
		extras.eject(new UsbVolume("disk4s1", tmp, "x"));
		assertEquals(3, calls[0]);
	}

	@Test
	void ejectReportsFailureAndRejectsOddIds() {
		var extras = new MacExtras(tmp, Optional.empty(), (in, cmd) -> new Commands.Result(1, new byte[0], "busy"), 0);
		assertThrows(IOException.class, () -> extras.eject(new UsbVolume("disk4s1", tmp, "x")));
		assertFalse(extras.canEject(new UsbVolume("-force", tmp, "x")));
	}

	@Test
	void platformIsFoundAndSaysNoOutsideMac() {
		var platform = ServiceLoader.load(Platform.class).stream().map(ServiceLoader.Provider::get).filter(MacPlatform.class::isInstance).findFirst().orElseThrow();
		assertEquals(System.getProperty("os.name").startsWith("Mac"), platform.isSupported());
	}
}
