package no.tryggusb.windows;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.windows.NCrypt.NCryptException;

/**
 * Maskinnøklar i TPM, gjennom «Microsoft Platform Crypto Provider».
 * Nøklane høyrer til den innlogga Windows-brukaren og kan ikkje eksporterast.
 * Det finst med vilje ingen reserveveg til programvarenøklar.
 */
final class TpmMachineKeyProvider implements MachineKeyProvider {

    static final String PROVIDER = "Microsoft Platform Crypto Provider";
    static final String KEY_PREFIX = "TryggUSB.";
    private static final Pattern KEY_NAME = Pattern.compile("TryggUSB\\.[A-Za-z0-9._-]{1,64}");

    private static final Pattern TPM_VERSION = Pattern.compile("TPM-Version:\\s*([0-9]+\\.[0-9]+)");

    private final Supplier<NCrypt> library;
    private NCrypt ncrypt;
    private long provider;
    private String failure;

    TpmMachineKeyProvider() {
        this(NCrypt::system);
    }

    TpmMachineKeyProvider(Supplier<NCrypt> library) {
        this.library = library;
    }

    @Override
    public synchronized boolean isAvailable() {
        try {
            open();
            return true;
        } catch (MachineKeyException e) {
            return false;
        }
    }

    @Override
    public synchronized String unavailableReason() {
        return isAvailable() ? "" : failure;
    }

    @Override
    public synchronized MachineKey create(String kid) throws MachineKeyException {
        String name = checkedName(KEY_PREFIX + kid);
        open();
        long key = 0;
        try {
            key = ncrypt.createP256(provider, name);
            return new TpmKey(name, key, toPublicKey(ncrypt.exportPublic(key)));
        } catch (NCryptException | GeneralSecurityException e) {
            if (key != 0) {
                deleteQuietly(key);
            }
            throw new MachineKeyException("Kunne ikkje laga nøkkel i TPM: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized MachineKey load(String keyRef) throws MachineKeyException {
        String name = checkedName(keyRef);
        open();
        long key = 0;
        try {
            key = ncrypt.openKey(provider, name);
            return new TpmKey(name, key, toPublicKey(ncrypt.exportPublic(key)));
        } catch (NCryptException | GeneralSecurityException e) {
            ncrypt.free(key);
            if (e instanceof NCryptException n && n.isMissingKey()) {
                throw new MachineKeyException("Maskinnøkkelen finst ikkje i TPM lenger. "
                        + "Godkjenn maskina på nytt med gjenopprettingsorda.", e);
            }
            throw new MachineKeyException("Kunne ikkje henta nøkkelen frå TPM: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void delete(String keyRef) throws MachineKeyException {
        String name = checkedName(keyRef);
        open();
        try {
            ncrypt.delete(ncrypt.openKey(provider, name));
        } catch (NCryptException e) {
            if (!e.isMissingKey()) {
                throw new MachineKeyException("Kunne ikkje sletta nøkkelen i TPM: " + e.getMessage(), e);
            }
        }
    }

    private void open() throws MachineKeyException {
        if (provider != 0) {
            return;
        }
        try {
            if (ncrypt == null) {
                ncrypt = library.get();
            }
            long opened = ncrypt.openProvider(PROVIDER);
            if (tpmVersion(ncrypt.platformType(opened)).startsWith("1.")) {
                ncrypt.free(opened);
                failure = "Maskina har TPM 1.2. TryggUSB krev TPM 2.0.";
                throw new MachineKeyException(failure);
            }
            provider = opened;
            failure = null;
        } catch (NCryptException | RuntimeException | LinkageError e) {
            failure = "Fann ikkje ein brukande TPM. TryggUSB krev TPM 2.0, og han må vera slått på i BIOS/UEFI. ("
                    + e.getMessage() + ")";
            throw new MachineKeyException(failure, e);
        }
    }

    /** Versjonen av TPM-en, t.d. «2.0», eller «ukjend». */
    synchronized String tpmVersion() throws MachineKeyException {
        open();
        return tpmVersion(ncrypt.platformType(provider));
    }

    static String tpmVersion(Optional<String> platformType) {
        Matcher matcher = TPM_VERSION.matcher(platformType.orElse(""));
        return matcher.find() ? matcher.group(1) : "ukjend";
    }

    private void deleteQuietly(long key) {
        try {
            ncrypt.delete(key);
        } catch (NCryptException e) {
            // Den opphavlege feilen er viktigare for brukaren.
        }
    }

    /** Hindrar at ein endra lokal fil får oss til å opna eller sletta andre program sine nøklar. */
    private static String checkedName(String name) throws MachineKeyException {
        if (name == null || !KEY_NAME.matcher(name).matches()) {
            throw new MachineKeyException("Ugyldig nøkkelnamn");
        }
        return name;
    }

    static ECPublicKey toPublicKey(byte[] xy) throws GeneralSecurityException {
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECPoint point = new ECPoint(new BigInteger(1, xy, 0, 32), new BigInteger(1, xy, 32, 32));
        return (ECPublicKey) KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(point, parameters.getParameterSpec(ECParameterSpec.class)));
    }

    static byte[] toXy(ECPublicKey key) {
        if (key.getParams().getCurve().getField().getFieldSize() != 256) {
            throw new IllegalArgumentException("Nøkkelen er ikkje på kurva P-256");
        }
        byte[] xy = new byte[64];
        putCoordinate(key.getW().getAffineX(), xy, 0);
        putCoordinate(key.getW().getAffineY(), xy, 32);
        return xy;
    }

    private static void putCoordinate(BigInteger value, byte[] target, int offset) {
        byte[] raw = value.toByteArray();
        int skip = Math.max(0, raw.length - 32);
        int length = raw.length - skip;
        System.arraycopy(raw, skip, target, offset + 32 - length, length);
    }

    private final class TpmKey implements MachineKey {
        private final String name;
        private final ECPublicKey publicKey;
        private long handle;

        TpmKey(String name, long handle, ECPublicKey publicKey) {
            this.name = name;
            this.handle = handle;
            this.publicKey = publicKey;
        }

        @Override
        public String keyRef() {
            return name;
        }

        @Override
        public ECPublicKey publicKey() {
            return publicKey;
        }

        @Override
        public synchronized byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException {
            if (handle == 0) {
                throw new MachineKeyException("Nøkkelen er lukka");
            }
            long peerHandle = 0;
            try {
                peerHandle = ncrypt.importPublic(provider, toXy(peer));
                return ncrypt.agreeAndHash(handle, peerHandle, prepend, append);
            } catch (NCryptException | IllegalArgumentException e) {
                throw new MachineKeyException("TPM kunne ikkje rekna ut nøkkelen: " + e.getMessage(), e);
            } finally {
                ncrypt.free(peerHandle);
            }
        }

        @Override
        public synchronized void close() {
            ncrypt.free(handle);
            handle = 0;
        }
    }
}
