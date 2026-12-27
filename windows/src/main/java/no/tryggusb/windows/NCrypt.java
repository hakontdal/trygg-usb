package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.LONG;
import static no.tryggusb.windows.Native.PTR;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Optional;

/**
 * Tynt lag over ncrypt.dll (Windows CNG). Berre funksjonane TryggUSB treng.
 * Handtak er ULONG_PTR og blir førte som long. Berre 64-bits Windows er støtta.
 */
final class NCrypt {

    static final int NTE_BAD_KEYSET = 0x80090016;
    static final int NTE_EXISTS = 0x8009000F;
    static final int NTE_NOT_SUPPORTED = 0x80090029;
    static final int NTE_NO_KEY = 0x8009000D;
    static final int NTE_NOT_FOUND = 0x80090011;

    /** Leverandøren skal aldri visa dialogar. */
    private static final int NCRYPT_SILENT_FLAG = 0x40;
    private static final int KDF_HASH_ALGORITHM = 0;
    private static final int KDF_SECRET_PREPEND = 1;
    private static final int KDF_SECRET_APPEND = 2;
    private static final int ECDH_PUBLIC_P256_MAGIC = 0x314B4345;
    private static final int COORDINATE = 32;
    private static final int PUBLIC_BLOB = 8 + 2 * COORDINATE;

    /** BCryptBuffer { ULONG cbBuffer; ULONG BufferType; PVOID pvBuffer; } */
    private static final long BUFFER_SIZE = MemoryLayout.structLayout(INT, INT, PTR).byteSize();
    /** BCryptBufferDesc { ULONG ulVersion; ULONG cBuffers; PBCryptBuffer pBuffers; } */
    private static final MemoryLayout BUFFER_DESC = MemoryLayout.structLayout(INT, INT, PTR);

    private final MethodHandle openStorageProvider;
    private final MethodHandle createPersistedKey;
    private final MethodHandle openKey;
    private final MethodHandle setProperty;
    private final MethodHandle getProperty;
    private final MethodHandle finalizeKey;
    private final MethodHandle exportKey;
    private final MethodHandle importKey;
    private final MethodHandle secretAgreement;
    private final MethodHandle deriveKey;
    private final MethodHandle deleteKey;
    private final MethodHandle freeObject;

    NCrypt(SymbolLookup lib) {
        openStorageProvider = Native.function(lib, "NCryptOpenStorageProvider", FunctionDescriptor.of(INT, PTR, PTR, INT));
        createPersistedKey = Native.function(lib, "NCryptCreatePersistedKey", FunctionDescriptor.of(INT, LONG, PTR, PTR, PTR, INT, INT));
        openKey = Native.function(lib, "NCryptOpenKey", FunctionDescriptor.of(INT, LONG, PTR, PTR, INT, INT));
        setProperty = Native.function(lib, "NCryptSetProperty", FunctionDescriptor.of(INT, LONG, PTR, PTR, INT, INT));
        getProperty = Native.function(lib, "NCryptGetProperty", FunctionDescriptor.of(INT, LONG, PTR, PTR, INT, PTR, INT));
        finalizeKey = Native.function(lib, "NCryptFinalizeKey", FunctionDescriptor.of(INT, LONG, INT));
        exportKey = Native.function(lib, "NCryptExportKey", FunctionDescriptor.of(INT, LONG, LONG, PTR, PTR, PTR, INT, PTR, INT));
        importKey = Native.function(lib, "NCryptImportKey", FunctionDescriptor.of(INT, LONG, LONG, PTR, PTR, PTR, PTR, INT, INT));
        secretAgreement = Native.function(lib, "NCryptSecretAgreement", FunctionDescriptor.of(INT, LONG, LONG, PTR, INT));
        deriveKey = Native.function(lib, "NCryptDeriveKey", FunctionDescriptor.of(INT, LONG, PTR, PTR, PTR, INT, PTR, INT));
        deleteKey = Native.function(lib, "NCryptDeleteKey", FunctionDescriptor.of(INT, LONG, INT));
        freeObject = Native.function(lib, "NCryptFreeObject", FunctionDescriptor.of(INT, LONG));
    }

    static NCrypt system() {
        return new NCrypt(Native.systemLibrary("ncrypt.dll"));
    }

    long openProvider(String name) throws NCryptException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(LONG);
            check("NCryptOpenStorageProvider", (int) openStorageProvider.invokeExact(out, Native.wide(arena, name), 0));
            return out.get(LONG, 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Tekst om brikka, t.d. «TPM-Version:2.0 ...». Tomt svar når leverandøren ikkje vil seia det. */
    Optional<String> platformType(long provider) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(1024, 8);
            MemorySegment size = arena.allocate(INT);
            // Bufferen er nullstilt og éin wchar større enn det vi melder frå om, så teksten er alltid avslutta.
            int status = (int) getProperty.invokeExact(provider, Native.wide(arena, "PCP_PLATFORM_TYPE"), buffer, 1022, size, 0);
            return status == 0 ? Optional.of(Native.readWide(buffer)) : Optional.empty();
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Lagar ein varig, ikkje-eksporterbar P-256-nøkkel for nøkkelutveksling. */
    long createP256(long provider, String keyName) throws NCryptException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(LONG);
            check("NCryptCreatePersistedKey", (int) createPersistedKey.invokeExact(provider, out,
                    Native.wide(arena, "ECDH_P256"), Native.wide(arena, keyName), 0, 0));
            long key = out.get(LONG, 0);
            try {
                MemorySegment policy = arena.allocateFrom(INT, 0);
                check("NCryptSetProperty(Export Policy)", (int) setProperty.invokeExact(key,
                        Native.wide(arena, "Export Policy"), policy, 4, NCRYPT_SILENT_FLAG));
                check("NCryptFinalizeKey", (int) finalizeKey.invokeExact(key, NCRYPT_SILENT_FLAG));
                return key;
            } catch (Throwable t) {
                free(key);
                throw t;
            }
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    long openKey(long provider, String keyName) throws NCryptException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(LONG);
            check("NCryptOpenKey", (int) openKey.invokeExact(provider, out, Native.wide(arena, keyName), 0, NCRYPT_SILENT_FLAG));
            return out.get(LONG, 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Gir x || y, 64 byte big-endian. */
    byte[] exportPublic(long key) throws NCryptException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment blob = arena.allocate(256, 8);
            MemorySegment size = arena.allocate(INT);
            check("NCryptExportKey", (int) exportKey.invokeExact(key, 0L, Native.wide(arena, "ECCPUBLICBLOB"),
                    MemorySegment.NULL, blob, 256, size, NCRYPT_SILENT_FLAG));
            byte[] data = blob.asSlice(0, Math.min(256, Integer.toUnsignedLong(size.get(INT, 0)))).toArray(ValueLayout.JAVA_BYTE);
            if (data.length != PUBLIC_BLOB || blob.get(INT, 0) != ECDH_PUBLIC_P256_MAGIC || blob.get(INT, 4) != COORDINATE) {
                throw new NCryptException("NCryptExportKey gav eit uventa nøkkelformat", 0);
            }
            return Arrays.copyOfRange(data, 8, PUBLIC_BLOB);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Les inn den offentlege nøkkelen til motparten hos same leverandør som den private. */
    long importPublic(long provider, byte[] xy) throws NCryptException {
        if (xy.length != 2 * COORDINATE) {
            throw new IllegalArgumentException("Ventar 64 byte");
        }
        byte[] blob = ByteBuffer.allocate(PUBLIC_BLOB).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(ECDH_PUBLIC_P256_MAGIC).putInt(COORDINATE).put(xy).array();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(LONG);
            check("NCryptImportKey", (int) importKey.invokeExact(provider, 0L, Native.wide(arena, "ECCPUBLICBLOB"),
                    MemorySegment.NULL, out, Native.bytes(arena, blob), blob.length, NCRYPT_SILENT_FLAG));
            return out.get(LONG, 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** SHA-256(prepend || Z || append). Rå Z kjem aldri ut av ncrypt. */
    byte[] agreeAndHash(long privateKey, long publicKey, byte[] prepend, byte[] append) throws NCryptException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(LONG);
            check("NCryptSecretAgreement", (int) secretAgreement.invokeExact(privateKey, publicKey, out, NCRYPT_SILENT_FLAG));
            long secret = out.get(LONG, 0);
            MemorySegment derived = arena.allocate(32, 8);
            try {
                MemorySegment algorithm = Native.wide(arena, "SHA256");
                int count = 1 + (prepend.length > 0 ? 1 : 0) + (append.length > 0 ? 1 : 0);
                MemorySegment buffers = arena.allocate(BUFFER_SIZE * count, 8);
                int i = 0;
                putBuffer(buffers, i++, KDF_HASH_ALGORITHM, algorithm, (int) algorithm.byteSize());
                if (prepend.length > 0) {
                    putBuffer(buffers, i++, KDF_SECRET_PREPEND, Native.bytes(arena, prepend), prepend.length);
                }
                if (append.length > 0) {
                    putBuffer(buffers, i, KDF_SECRET_APPEND, Native.bytes(arena, append), append.length);
                }
                MemorySegment desc = arena.allocate(BUFFER_DESC);
                desc.set(INT, 0, 0);
                desc.set(INT, 4, count);
                desc.set(PTR, 8, buffers);
                MemorySegment size = arena.allocate(INT);
                check("NCryptDeriveKey", (int) deriveKey.invokeExact(secret, Native.wide(arena, "HASH"), desc, derived, 32, size, 0));
                if (size.get(INT, 0) != 32) {
                    throw new NCryptException("NCryptDeriveKey gav feil lengd", 0);
                }
                return derived.toArray(ValueLayout.JAVA_BYTE);
            } finally {
                derived.fill((byte) 0);
                free(secret);
            }
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Slettar nøkkelen. Ved suksess er òg handtaket frigitt. */
    void delete(long key) throws NCryptException {
        try {
            check("NCryptDeleteKey", (int) deleteKey.invokeExact(key, NCRYPT_SILENT_FLAG));
        } catch (Throwable t) {
            free(key);
            throw rethrow(t);
        }
    }

    void free(long handle) {
        if (handle == 0) {
            return;
        }
        try {
            int ignored = (int) freeObject.invokeExact(handle);
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    private static void putBuffer(MemorySegment buffers, int index, int type, MemorySegment data, int length) {
        long base = index * BUFFER_SIZE;
        buffers.set(INT, base, length);
        buffers.set(INT, base + 4, type);
        buffers.set(PTR, base + 8, data);
    }

    private static void check(String function, int status) throws NCryptException {
        if (status != 0) {
            throw new NCryptException(function, status);
        }
    }

    private static NCryptException rethrow(Throwable t) {
        if (t instanceof NCryptException e) {
            return e;
        }
        throw Native.unexpected(t);
    }

    static final class NCryptException extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;

        NCryptException(String function, int status) {
            super(status == 0 ? function : "%s feila med kode 0x%08X".formatted(function, status));
            this.status = status;
        }

        int status() {
            return status;
        }

        boolean isMissingKey() {
            return status == NTE_BAD_KEYSET || status == NTE_NO_KEY || status == NTE_NOT_FOUND;
        }
    }
}
