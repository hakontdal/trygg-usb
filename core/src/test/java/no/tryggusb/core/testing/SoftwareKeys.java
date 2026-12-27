// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.testing;

import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MachineKeyProvider;

import javax.crypto.KeyAgreement;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * BERRE FOR TESTAR. Etterliknar tryggleiksbrikka med nøklar i vanlege filer.
 * Klassen ligg i test-jar og kjem aldri med i programmet.
 */
public final class SoftwareKeys implements MachineKeyProvider {

	private final Path dir;
	public volatile boolean available = true;

	public SoftwareKeys(Path dir) {
		this.dir = dir;
	}

	@Override
	public boolean isAvailable() {
		return available;
	}

	@Override
	public String unavailableReason() {
		return "Testbrikka er slått av.";
	}

	@Override
	public MachineKey create(String kid) throws MachineKeyException {
		requireAvailable();
		try {
			var generator = KeyPairGenerator.getInstance("EC");
			generator.initialize(new ECGenParameterSpec("secp256r1"));
			var pair = generator.generateKeyPair();
			Files.createDirectories(dir);
			var name = "test-" + java.util.HexFormat.of().formatHex(kid.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
			Files.write(dir.resolve(name + ".key"), pair.getPrivate().getEncoded());
			Files.write(dir.resolve(name + ".pub"), pair.getPublic().getEncoded());
			return load(name);
		} catch (GeneralSecurityException | IOException e) {
			throw new MachineKeyException("Klarte ikkje å laga testnøkkel", e);
		}
	}

	@Override
	public MachineKey load(String keyRef) throws MachineKeyException {
		requireAvailable();
		try {
			var factory = KeyFactory.getInstance("EC");
			var priv = factory.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(dir.resolve(keyRef + ".key"))));
			var pub = (ECPublicKey) factory.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(dir.resolve(keyRef + ".pub"))));
			return new MachineKey() {
				@Override
				public String keyRef() {
					return keyRef;
				}

				@Override
				public ECPublicKey publicKey() {
					return pub;
				}

				@Override
				public byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException {
					try {
						var agreement = KeyAgreement.getInstance("ECDH");
						agreement.init(priv);
						agreement.doPhase(peer, true);
						var digest = MessageDigest.getInstance("SHA-256");
						digest.update(prepend);
						digest.update(agreement.generateSecret());
						digest.update(append);
						return digest.digest();
					} catch (GeneralSecurityException e) {
						throw new MachineKeyException("ECDH feila", e);
					}
				}

				@Override
				public void close() {
				}
			};
		} catch (GeneralSecurityException | IOException e) {
			throw new MachineKeyException("Testnøkkelen finst ikkje", e);
		}
	}

	@Override
	public void delete(String keyRef) throws MachineKeyException {
		try {
			Files.deleteIfExists(dir.resolve(keyRef + ".key"));
			Files.deleteIfExists(dir.resolve(keyRef + ".pub"));
		} catch (IOException e) {
			throw new MachineKeyException("Klarte ikkje å sletta testnøkkel", e);
		}
	}

	public long count() throws IOException {
		if (!Files.isDirectory(dir)) {
			return 0;
		}
		try (var files = Files.list(dir)) {
			return files.filter(f -> f.toString().endsWith(".key")).count();
		}
	}

	private void requireAvailable() throws MachineKeyException {
		if (!available) {
			throw new MachineKeyException(unavailableReason());
		}
	}
}
