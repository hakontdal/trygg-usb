package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

import javax.crypto.KeyAgreement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;

/**
 * Brukar ekte TPM når maskina har det. Med -Dtryggusb.test.ncrypt=C:\...\ncrypt_fake.dll blir
 * den etterlikna utgåva i src/test/native brukt i staden.
 */
@EnabledOnOs(OS.WINDOWS)
class TpmMachineKeyTest {

    private static final byte[] PREPEND = {0, 0, 0, 1};
    private static final byte[] APPEND = "\0\0\0\u000eECDH-ES+A256KW\0\0\0\0\0\0\0\0\0\0\1\0".getBytes(StandardCharsets.ISO_8859_1);
    private static final String KID = "m.test-" + System.nanoTime();

    private TpmMachineKeyProvider provider;

    @BeforeEach
    void open() {
        String fake = System.getProperty("tryggusb.test.ncrypt");
        provider = fake == null ? new TpmMachineKeyProvider()
                : new TpmMachineKeyProvider(() -> new NCrypt(SymbolLookup.libraryLookup(Path.of(fake), Arena.global())));
        assumeTrue(provider.isAvailable(), () -> provider.unavailableReason());
    }

    private static KeyPair softwareKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static byte[] secret(KeyPair own, ECPublicKey peer) throws Exception {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(own.getPrivate());
        agreement.doPhase(peer, true);
        return agreement.generateSecret();
    }

    private static byte[] sha256(byte[]... parts) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (byte[] part : parts) {
            digest.update(part);
        }
        return digest.digest();
    }

    @Test
    void sameAnswerAsSoftwareAfterReload() throws Exception {
        String ref;
        ECPublicKey hardware;
        try (MachineKey key = provider.create(KID)) {
            ref = key.keyRef();
            hardware = key.publicKey();
        }
        try (MachineKey key = provider.load(ref)) {
            assertEquals("TryggUSB." + KID, ref);
            assertEquals(hardware.getW(), key.publicKey().getW());
            KeyPair peer = softwareKey();
            byte[] z = secret(peer, hardware);
            ECPublicKey peerPublic = (ECPublicKey) peer.getPublic();
            assertArrayEquals(sha256(PREPEND, z, APPEND), key.deriveSha256(peerPublic, PREPEND, APPEND));
            assertArrayEquals(sha256(z), key.deriveSha256(peerPublic, new byte[0], new byte[0]));
        } finally {
            provider.delete(ref);
        }
        assertThrows(MachineKeyException.class, () -> provider.load(ref));
        provider.delete(ref);
    }

    /** Om lag kvar 256. hemmelegheit startar med ein null. Då må lengda framleis vera 32 byte. */
    @Test
    void secretWithLeadingZero() throws Exception {
        try (MachineKey key = provider.create(KID + "z")) {
            KeyPair peer;
            byte[] z;
            do {
                peer = softwareKey();
                z = secret(peer, key.publicKey());
            } while (z[0] != 0);
            assertArrayEquals(sha256(PREPEND, z, APPEND), key.deriveSha256((ECPublicKey) peer.getPublic(), PREPEND, APPEND));
        } finally {
            provider.delete("TryggUSB." + KID + "z");
        }
    }

    @Test
    void closedKeyIsUnusable() throws Exception {
        MachineKey key = provider.create(KID + "c");
        try {
            key.close();
            key.close();
            ECPublicKey peer = (ECPublicKey) softwareKey().getPublic();
            assertThrows(MachineKeyException.class, () -> key.deriveSha256(peer, PREPEND, APPEND));
        } finally {
            provider.delete(key.keyRef());
        }
    }

    @Test
    void refusesForeignKeyNames() {
        assertThrows(MachineKeyException.class, () -> provider.load("Annan nøkkel"));
        assertThrows(MachineKeyException.class, () -> provider.delete("Microsoft.Something"));
        assertTrue(provider.isAvailable());
    }

    @Test
    void readsTpmVersion() throws Exception {
        assertEquals("1.2", TpmMachineKeyProvider.tpmVersion(java.util.Optional.of("TPM-Version:1.2 -Level:2")));
        assertEquals("ukjend", TpmMachineKeyProvider.tpmVersion(java.util.Optional.empty()));
        assertEquals("2.0", provider.tpmVersion());
    }

    @Test
    void coordinatesKeepLeadingZeros() throws Exception {
        for (int i = 0; i < 600; i++) {
            ECPublicKey key = (ECPublicKey) softwareKey().getPublic();
            byte[] xy = TpmMachineKeyProvider.toXy(key);
            assertEquals(key.getW().getAffineX(), new BigInteger(1, xy, 0, 32));
            assertEquals(key.getW(), TpmMachineKeyProvider.toPublicKey(xy).getW());
        }
    }
}
