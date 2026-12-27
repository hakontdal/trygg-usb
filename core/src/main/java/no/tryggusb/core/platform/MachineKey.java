// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.security.interfaces.ECPublicKey;

/** Ein P-256-nøkkel der den private delen ligg i tryggleiksbrikka. */
public interface MachineKey extends AutoCloseable {

	/** Referanse som kjernen lagrar lokalt og gir til {@link MachineKeyProvider#load(String)}. */
	String keyRef();

	ECPublicKey publicKey();

	/**
	 * Gjer ECDH med {@code peer} og returnerer SHA-256(prepend || Z || append), 32 byte.
	 * Z er x-koordinaten til det delte punktet: 32 byte, big-endian, med leiande nullar.
	 * Kjernen har alt kontrollert at {@code peer} er eit gyldig punkt på P-256.
	 */
	byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException;

	@Override
	void close();
}
