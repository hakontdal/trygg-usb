// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Finn eit FSKit-tillegg som kan visa disken.
 * <ol>
 * <li>Vårt eige i TryggUSB.app. Det krev at pakken er signert med eit betalt Apple-medlemskap.</li>
 * <li>Tillegget i ein installert Cryptomator 1.20 eller nyare.</li>
 * </ol>
 * At tillegget finst, tyder ikkje at det er slått på i Systeminnstillingar. Det viser seg først ved montering.
 */
final class FsKitExtensions {

	static final String OWN_TYPE = "tryggusbfs";
	static final String CRYPTOMATOR_TYPE = "cryptomatorfs";

	private FsKitExtensions() {
	}

	static Optional<String> find() {
		return find(System.getProperty("os.name", ""), System.getProperty("os.version", ""), System.getProperty("os.arch", ""), //
				MacPlatform.appContents(), //
				List.of(Path.of("/Applications/Cryptomator.app"), Path.of(System.getProperty("user.home"), "Applications/Cryptomator.app")));
	}

	static Optional<String> find(String osName, String osVersion, String osArch, Optional<Path> ownContents, List<Path> cryptomatorApps) {
		if (!osName.startsWith("Mac") || !osArch.equals("aarch64") || major(osVersion) < 27) {
			return Optional.empty();
		}
		if (ownContents.isPresent() && hasExtension(ownContents.get())) {
			return Optional.of(OWN_TYPE);
		}
		for (Path app : cryptomatorApps) {
			if (hasExtension(app.resolve("Contents"))) {
				return Optional.of(CRYPTOMATOR_TYPE);
			}
		}
		return Optional.empty();
	}

	private static int major(String version) {
		try {
			return Integer.parseInt(version.split("\\.")[0]);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static boolean hasExtension(Path contents) {
		Path extensions = contents.resolve("Extensions");
		if (!Files.isDirectory(extensions)) {
			return false;
		}
		try (var found = Files.newDirectoryStream(extensions, "*.appex")) {
			return found.iterator().hasNext();
		} catch (IOException e) {
			return false;
		}
	}
}
