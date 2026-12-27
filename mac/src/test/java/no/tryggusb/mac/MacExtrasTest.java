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
		var extras = new MacExtras(agent, Optional.of(Path.of("/Applications/A & B.app")), null);
		extras.setAutostart(true);
		assertTrue(extras.autostartEnabled());
		assertEquals("no.tryggusb.app", Plist.topLevel(Files.readAllBytes(agent)).get("Label"));
		assertTrue(Files.readString(agent).contains("/Applications/A &amp; B.app"));
		extras.setAutostart(false);
		assertFalse(extras.autostartEnabled());
	}

	@Test
	void ejectReportsFailureAndRejectsOddIds() {
		var extras = new MacExtras(tmp, Optional.empty(), (in, cmd) -> new Commands.Result(1, new byte[0], "busy"));
		assertThrows(IOException.class, () -> extras.eject(new UsbVolume("disk4s1", tmp, "x")));
		assertFalse(extras.canEject(new UsbVolume("-force", tmp, "x")));
	}

	@Test
	void platformIsFoundAndSaysNoOutsideMac() {
		var platform = ServiceLoader.load(Platform.class).stream().map(ServiceLoader.Provider::get).filter(MacPlatform.class::isInstance).findFirst().orElseThrow();
		assertEquals(System.getProperty("os.name").startsWith("Mac"), platform.isSupported());
	}
}
