// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import javax.crypto.KeyAgreement;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;

/** ECDH i programvare. Brukt til eingongsnøklar og gjenopprettingsnøkkelen, aldri til maskinnøkkelen. */
final class SoftwareEcdh {

	private SoftwareEcdh() {
	}

	static byte[] deriveSha256(ECPrivateKey own, ECPublicKey peer, byte[] prepend, byte[] append) throws GeneralSecurityException {
		var agreement = KeyAgreement.getInstance("ECDH");
		agreement.init(own);
		agreement.doPhase(peer, true);
		var z = agreement.generateSecret();
		try {
			if (z.length != P256.COORDINATE_LENGTH) {
				throw new GeneralSecurityException("Uventa lengd på delt hemmelegheit");
			}
			var digest = MessageDigest.getInstance("SHA-256");
			digest.update(prepend);
			digest.update(z);
			digest.update(append);
			return digest.digest();
		} finally {
			Arrays.fill(z, (byte) 0);
		}
	}
}
