// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.platform.MachineKeyException;

import java.security.interfaces.ECPublicKey;

/** Den eine operasjonen JWE treng frå ein privat nøkkel. */
@FunctionalInterface
interface KeyDeriver {

	/** SHA-256(prepend || Z || append). Sjå {@link no.tryggusb.core.platform.MachineKey#deriveSha256}. */
	byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException;
}
