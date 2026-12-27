package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.LONG;
import static no.tryggusb.windows.Native.PTR;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.Optional;

/** Dei få registerkalla TryggUSB treng. Skriv berre under HKEY_CURRENT_USER, så det krev ikkje elevert tilgang. */
final class Registry {

    static final long HKEY_CURRENT_USER = 0xFFFF_FFFF_8000_0001L;
    static final long HKEY_LOCAL_MACHINE = 0xFFFF_FFFF_8000_0002L;

    private static final int RRF_RT_REG_SZ = 0x2;
    private static final int REG_SZ = 1;
    private static final int ERROR_FILE_NOT_FOUND = 2;
    private static final int MAX_BYTES = 8192;

    private final MethodHandle getValue;
    private final MethodHandle setKeyValue;
    private final MethodHandle deleteKeyValue;

    Registry() {
        SymbolLookup lib = Native.systemLibrary("advapi32.dll");
        getValue = Native.function(lib, "RegGetValueW", FunctionDescriptor.of(INT, LONG, PTR, PTR, INT, PTR, PTR, PTR));
        setKeyValue = Native.function(lib, "RegSetKeyValueW", FunctionDescriptor.of(INT, LONG, PTR, PTR, INT, PTR, INT));
        deleteKeyValue = Native.function(lib, "RegDeleteKeyValueW", FunctionDescriptor.of(INT, LONG, PTR, PTR));
    }

    Optional<String> readString(long root, String key, String name) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = arena.allocate(MAX_BYTES, 8);
            MemorySegment size = arena.allocateFrom(INT, MAX_BYTES);
            int status = (int) getValue.invokeExact(root, Native.wide(arena, key), Native.wide(arena, name),
                    RRF_RT_REG_SZ, MemorySegment.NULL, data, size);
            return status == 0 ? Optional.of(Native.readWide(data)) : Optional.empty();
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    void writeUserString(String key, String name, String value) throws IOException {
        int status;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = Native.wide(arena, value);
            status = (int) setKeyValue.invokeExact(HKEY_CURRENT_USER, Native.wide(arena, key), Native.wide(arena, name),
                    REG_SZ, data, (int) data.byteSize());
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
        if (status != 0) {
            throw new IOException("Kunne ikkje skriva til registeret (kode " + status + ")");
        }
    }

    void deleteUserValue(String key, String name) throws IOException {
        int status;
        try (Arena arena = Arena.ofConfined()) {
            status = (int) deleteKeyValue.invokeExact(HKEY_CURRENT_USER, Native.wide(arena, key), Native.wide(arena, name));
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
        if (status != 0 && status != ERROR_FILE_NOT_FOUND) {
            throw new IOException("Kunne ikkje sletta frå registeret (kode " + status + ")");
        }
    }
}
