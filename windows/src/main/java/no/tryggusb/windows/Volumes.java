package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.LONG;
import static no.tryggusb.windows.Native.PTR;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Optional;

/** Spørsmål til Windows om diskar. Ingen av kalla krev elevert tilgang. */
final class Volumes {

    static final int DRIVE_REMOVABLE = 2;
    static final int DRIVE_FIXED = 3;
    static final int BUS_TYPE_USB = 7;

    private static final int GENERIC_READ_WRITE = 0xC0000000;
    private static final int FILE_SHARE_READ_WRITE = 3;
    private static final int OPEN_EXISTING = 3;
    private static final int IOCTL_STORAGE_QUERY_PROPERTY = 0x002D1400;
    private static final int IOCTL_STORAGE_EJECT_MEDIA = 0x002D4808;
    private static final int FSCTL_LOCK_VOLUME = 0x00090018;
    private static final int FSCTL_DISMOUNT_VOLUME = 0x00090020;
    private static final int SEM_FAILCRITICALERRORS = 1;
    private static final int LOCK_ATTEMPTS = 15;
    private static final long LOCK_PAUSE_MILLIS = 200;

    private static final StructLayout CAPTURE = Linker.Option.captureStateLayout();
    private static final long LAST_ERROR = CAPTURE.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError"));

    private final MethodHandle getLogicalDrives;
    private final MethodHandle getDriveType;
    private final MethodHandle getVolumeName;
    private final MethodHandle getVolumeInformation;
    private final MethodHandle createFile;
    private final MethodHandle deviceIoControl;
    private final MethodHandle closeHandle;
    private final MethodHandle setThreadErrorMode;

    Volumes() {
        SymbolLookup lib = Native.systemLibrary("kernel32.dll");
        Linker.Option lastError = Linker.Option.captureCallState("GetLastError");
        getLogicalDrives = Native.function(lib, "GetLogicalDrives", FunctionDescriptor.of(INT));
        getDriveType = Native.function(lib, "GetDriveTypeW", FunctionDescriptor.of(INT, PTR));
        getVolumeName = Native.function(lib, "GetVolumeNameForVolumeMountPointW", FunctionDescriptor.of(INT, PTR, PTR, INT));
        getVolumeInformation = Native.function(lib, "GetVolumeInformationW",
                FunctionDescriptor.of(INT, PTR, PTR, INT, PTR, PTR, PTR, PTR, INT));
        createFile = Native.function(lib, "CreateFileW", FunctionDescriptor.of(LONG, PTR, INT, INT, PTR, INT, INT, LONG), lastError);
        deviceIoControl = Native.function(lib, "DeviceIoControl",
                FunctionDescriptor.of(INT, LONG, INT, PTR, INT, PTR, INT, PTR, PTR), lastError);
        closeHandle = Native.function(lib, "CloseHandle", FunctionDescriptor.of(INT, LONG));
        setThreadErrorMode = Native.function(lib, "SetThreadErrorMode", FunctionDescriptor.of(INT, INT, PTR));
    }

    /** Hindrar dialogen «Set inn ein disk» for tomme kortlesarar. Gjeld berre gjeldande tråd. */
    void suppressMediaDialogs() {
        try {
            int ignored = (int) setThreadErrorMode.invokeExact(SEM_FAILCRITICALERRORS, MemorySegment.NULL);
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Bit 0 er A:, bit 1 er B: og så vidare. */
    int driveMask() {
        try {
            return (int) getLogicalDrives.invokeExact();
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    int driveType(char letter) {
        try (Arena arena = Arena.ofConfined()) {
            return (int) getDriveType.invokeExact(Native.wide(arena, letter + ":\\"));
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** T.d. \\?\Volume{...}\ . Same volum får same svar så lenge det er tilkopla. */
    Optional<String> volumeGuid(char letter) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(200, 2);
            int ok = (int) getVolumeName.invokeExact(Native.wide(arena, letter + ":\\"), buffer, 100);
            return ok != 0 ? Optional.of(Native.readWide(buffer)) : Optional.empty();
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Namnet på disken. Tomt svar når det ikkje finst noko lesbart filsystem der. */
    Optional<String> label(char letter) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocate(522, 2);
            int ok = (int) getVolumeInformation.invokeExact(Native.wide(arena, letter + ":\\"), name, 261,
                    MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL, 0);
            return ok != 0 ? Optional.of(Native.readWide(name)) : Optional.empty();
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Verdi frå STORAGE_BUS_TYPE, eller -1 når Windows ikkje svarar, t.d. for monterte WinFsp-diskar. */
    int busType(char letter) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment state = arena.allocate(CAPTURE);
            long handle = open(arena, state, letter, 0);
            if (handle == -1) {
                return -1;
            }
            try {
                // STORAGE_PROPERTY_QUERY med StorageDeviceProperty og PropertyStandardQuery, begge 0.
                MemorySegment query = arena.allocate(12, 4);
                MemorySegment descriptor = arena.allocate(1024, 8);
                MemorySegment returned = arena.allocate(INT);
                int ok = (int) deviceIoControl.invokeExact(state, handle, IOCTL_STORAGE_QUERY_PROPERTY,
                        query, 12, descriptor, 1024, returned, MemorySegment.NULL);
                // BusType ligg på byte 28 i STORAGE_DEVICE_DESCRIPTOR.
                return ok != 0 && returned.get(INT, 0) >= 32 ? descriptor.get(INT, 28) : -1;
            } finally {
                close(handle);
            }
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Låser, koplar frå og løyser ut. Feilar utan å endra noko når eit program har filer opne på disken. */
    void eject(char letter) throws IOException, InterruptedException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment state = arena.allocate(CAPTURE);
            long handle = open(arena, state, letter, GENERIC_READ_WRITE);
            if (handle == -1) {
                throw new IOException("Fekk ikkje tilgang til USB-eininga (kode " + state.get(ValueLayout.JAVA_INT, LAST_ERROR) + ")");
            }
            try {
                int attempt = 1;
                while (!control(arena, state, handle, FSCTL_LOCK_VOLUME)) {
                    if (attempt++ >= LOCK_ATTEMPTS) {
                        throw new IOException("USB-eininga er i bruk av eit anna program. Lukk opne filer og prøv igjen.");
                    }
                    Thread.sleep(LOCK_PAUSE_MILLIS);
                }
                if (!control(arena, state, handle, FSCTL_DISMOUNT_VOLUME)
                        || !control(arena, state, handle, IOCTL_STORAGE_EJECT_MEDIA)) {
                    throw new IOException("Windows kunne ikkje løysa ut USB-eininga (kode "
                            + state.get(ValueLayout.JAVA_INT, LAST_ERROR) + ")");
                }
            } finally {
                close(handle);
            }
        }
    }

    private boolean control(Arena arena, MemorySegment state, long handle, int code) {
        try {
            MemorySegment returned = arena.allocate(INT);
            int ok = (int) deviceIoControl.invokeExact(state, handle, code,
                    MemorySegment.NULL, 0, MemorySegment.NULL, 0, returned, MemorySegment.NULL);
            return ok != 0;
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    private long open(Arena arena, MemorySegment state, char letter, int access) {
        try {
            return (long) createFile.invokeExact(state, Native.wide(arena, "\\\\.\\" + letter + ":"), access,
                    FILE_SHARE_READ_WRITE, MemorySegment.NULL, OPEN_EXISTING, 0, 0L);
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    private void close(long handle) {
        try {
            int ignored = (int) closeHandle.invokeExact(handle);
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }
}
