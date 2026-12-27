// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.platform.MachineKeyException;

import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.List;

/** Gjenopprettingsnøkkelen: eit P-256-nøkkelpar der den private delen blir vist som 24 ord. */
final class RecoveryKey implements KeyDeriver, AutoCloseable {

	private final byte[] scalar;
	private final ECPublicKey publicKey;

	private RecoveryKey(byte[] scalar) throws InvalidKeyException {
		this.scalar = scalar;
		this.publicKey = P256.publicFromPrivate(scalar);
	}

	static RecoveryKey generate(SecureRandom random) {
		var scalar = new byte[32];
		do {
			random.nextBytes(scalar);
		} while (!P256.isValidScalar(scalar));
		try {
			return new RecoveryKey(scalar);
		} catch (InvalidKeyException e) {
			throw new IllegalStateException(e);
		}
	}

	static RecoveryKey fromWords(String words) throws TryggUsbException {
		var scalar = RecoveryWords.decode(words);
		try {
			return new RecoveryKey(scalar);
		} catch (InvalidKeyException e) {
			Arrays.fill(scalar, (byte) 0);
			throw new TryggUsbException(TryggUsbException.Code.WRONG_WORDS, "Orda er ikkje ein gyldig gjenopprettingsnøkkel.");
		}
	}

	List<String> words() {
		return RecoveryWords.encode(scalar);
	}

	ECPublicKey publicKey() {
		return publicKey;
	}

	@Override
	public byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException {
		try {
			return SoftwareEcdh.deriveSha256(P256.privateKey(scalar), peer, prepend, append);
		} catch (GeneralSecurityException e) {
			throw new MachineKeyException("Nøkkelutveksling feila", e);
		}
	}

	@Override
	public void close() {
		Arrays.fill(scalar, (byte) 0);
	}
}
