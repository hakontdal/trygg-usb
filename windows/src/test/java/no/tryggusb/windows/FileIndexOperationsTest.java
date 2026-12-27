package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;

import org.cryptomator.jfuse.api.FuseOperations;
import org.cryptomator.jfuse.api.Stat;
import org.cryptomator.jfuse.win.extr.fuse3.fuse_stat;
import org.junit.jupiter.api.Test;

class FileIndexOperationsTest {

    private static FileIndexOperations returning(int result) {
        return FileIndexOperations.wrap((FuseOperations) Proxy.newProxyInstance(FuseOperations.class.getClassLoader(),
                new Class<?>[] {FuseOperations.class}, (proxy, method, arguments) -> result));
    }

    private static long index(FileIndexOperations operations, String path) throws Exception {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = fuse_stat.allocate(arena);
            Constructor<?> constructor = Class.forName("org.cryptomator.jfuse.win.StatImpl").getDeclaredConstructor(MemorySegment.class);
            constructor.setAccessible(true);
            operations.getattr(path, (Stat) constructor.newInstance(segment), null);
            return fuse_stat.st_ino(segment);
        }
    }

    @Test
    void differentFilesHaveDifferentIndexes() throws Exception {
        FileIndexOperations operations = returning(0);
        assertNotEquals(0, index(operations, "/a.docx"));
        assertEquals(index(operations, "/a.docx"), index(operations, "/a.docx"));
        assertNotEquals(index(operations, "/a.docx"), index(operations, "/~a.tmp"));
        assertNotEquals(index(operations, "/a.docx"), index(returning(0), "/a.docx"));
    }

    @Test
    void failedLookupIsLeftAlone() throws Exception {
        assertEquals(0, index(returning(-2), "/finst-ikkje"));
    }
}
