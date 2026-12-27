package no.tryggusb.windows;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

import org.cryptomator.jfuse.api.FileInfo;
import org.cryptomator.jfuse.api.FuseOperations;
import org.cryptomator.jfuse.api.FuseOperationsDecorator;
import org.cryptomator.jfuse.api.Stat;
import org.cryptomator.jfuse.win.extr.fuse3.fuse_stat;

/**
 * Gir kvar fil på den monterte disken sin eigen filindeks (st_ino).
 *
 * <p>fuse-nio-adapter 7.1.0 set han aldri, så alle filer får indeks 0. Program som samanliknar filindeksar for å
 * sjå om to stiar er same fil, trur då at alle filer er like. Files.move i Java hoppar til dømes stilt over
 * byte av ei fil. Den nye versjonen blir liggjande att under det mellombelse namnet, og brukaren kan mista data.
 *
 * <p>Indeksen er ein salta hash av stien. Han er stabil så lenge disken er open. Saltet gjer at ingen kan laga to
 * filnamn med same indeks på førehand.
 */
record FileIndexOperations(FuseOperations delegate, byte[] salt) implements FuseOperationsDecorator {

    /** StatImpl i jfuse er ikkje offentleg og har ingen metode for st_ino, så minneområdet blir henta herifrå. */
    private static final MethodHandle SEGMENT = findSegment();

    static FileIndexOperations wrap(FuseOperations operations) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return new FileIndexOperations(operations, salt);
    }

    @Override
    public int getattr(String path, Stat stat, FileInfo fi) {
        int result = delegate.getattr(path, stat, fi);
        if (result == 0) {
            fuse_stat.st_ino(segment(stat), indexOf(path));
        }
        return result;
    }

    long indexOf(String path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            long index = ByteBuffer.wrap(digest.digest(path.getBytes(StandardCharsets.UTF_8))).getLong();
            // 0 og -1 tyder «ukjend» for ein del program.
            return index == 0 || index == -1 ? 1 : index;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MemorySegment segment(Stat stat) {
        try {
            return (MemorySegment) SEGMENT.invokeExact(stat);
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    private static MethodHandle findSegment() {
        try {
            Class<?> type = Class.forName("org.cryptomator.jfuse.win.StatImpl");
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                    .findVirtual(type, "segment", MethodType.methodType(MemorySegment.class))
                    .asType(MethodType.methodType(MemorySegment.class, Stat.class));
        } catch (ReflectiveOperationException e) {
            // Utan filindeksar er disken utrygg. Då skal han heller ikkje monterast.
            throw new ExceptionInInitializerError(e);
        }
    }
}
