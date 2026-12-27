// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import javax.crypto.KeyAgreement;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

/** Kontrollerer at ein maskinnøkkel reknar det same som ein programvarenøkkel. */
public final class MachineKeySelfTest {

	private MachineKeySelfTest() {
	}

	/** Kastar dersom nøkkelen reknar feil. Kjernen køyrer dette for kvar nye nøkkel. */
	public static void run(MachineKey key) throws MachineKeyException {
		try {
			var generator = KeyPairGenerator.getInstance("EC");
			generator.initialize(new ECGenParameterSpec("secp256r1"));
			byte[] prepend = {0, 0, 0, 1};
			byte[] append = {1, 2, 3, 4, 5};
			// fleire rundar, og minst éin der Z startar med null. Det skjer i om lag 1 av 256 rundar
			boolean leadingZero = false;
			for (int i = 0; i < 4 || !leadingZero && i < 5000; i++) {
				var peer = generator.generateKeyPair();
				var agreement = KeyAgreement.getInstance("ECDH");
				agreement.init(peer.getPrivate());
				agreement.doPhase(key.publicKey(), true);
				var z = agreement.generateSecret();
				boolean zero = z[0] == 0;
				if (i >= 3 && !zero) {
					continue;
				}
				leadingZero |= zero;
				var digest = MessageDigest.getInstance("SHA-256");
				digest.update(prepend);
				digest.update(z);
				digest.update(append);
				if (!MessageDigest.isEqual(digest.digest(), key.deriveSha256((ECPublicKey) peer.getPublic(), prepend.clone(), append.clone()))) {
					throw new MachineKeyException("Maskinnøkkelen reknar feil" + (zero ? " når hemmelegheita startar med null" : ""));
				}
			}
		} catch (GeneralSecurityException e) {
			throw new MachineKeyException("Sjølvtesten av maskinnøkkelen feila", e);
		}
	}
}
