// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import org.cryptomator.cryptofs.CryptoFileSystemProperties;
import org.cryptomator.cryptofs.CryptoFileSystemProvider;
import org.cryptomator.cryptolib.api.Masterkey;

import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;

/** Ein ekte Cryptomator-kvelv med fast testnøkkel, så prøvene går gjennom krypteringa. */
final class TestVault {

	private TestVault() {
	}

	static FileSystem create(Path directory) throws Exception {
		var properties = CryptoFileSystemProperties.cryptoFileSystemProperties() //
				.withKeyLoader(id -> new Masterkey(new byte[64])).build();
		Files.createDirectory(directory);
		CryptoFileSystemProvider.initialize(directory, properties, URI.create("test:key"));
		return CryptoFileSystemProvider.newFileSystem(directory, properties);
	}
}
