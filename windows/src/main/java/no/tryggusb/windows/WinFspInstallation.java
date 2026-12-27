package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.PTR;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

/** Finn WinFsp og kontrollerer versjonen. */
final class WinFspInstallation {

    /**
     * CVE-2026-7162 gjeld 2.2.26112 og eldre. Feilen kan gi ein lokal angripar full kontroll over maskina.
     * Kjelde: Cyber Security Agency of Singapore, AL-2026-086.
     */
    static final Version LAST_VULNERABLE = new Version(2, 2, 26112);
    static final String DOWNLOAD = "https://winfsp.dev/rel/";

    record Version(int major, int minor, int build) implements Comparable<Version> {
        @Override
        public int compareTo(Version other) {
            int c = Integer.compare(major, other.major);
            c = c != 0 ? c : Integer.compare(minor, other.minor);
            return c != 0 ? c : Integer.compare(build, other.build);
        }

        @Override
        public String toString() {
            return major + "." + minor + "." + build;
        }
    }

    private WinFspInstallation() {
    }

    /** Tomt svar når WinFsp er på plass og trygg å bruka. Elles ei forklaring til brukaren. */
    static Optional<String> problem() {
        Path dll = library();
        if (!Files.isRegularFile(dll)) {
            return Optional.of("WinFsp manglar. Last ned og installer nyaste versjon frå " + DOWNLOAD
                    + " . Installasjonen krev elevert tilgang.");
        }
        return assess(fileVersion(dll));
    }

    static Optional<String> assess(Optional<Version> version) {
        if (version.isEmpty()) {
            return Optional.of("Kunne ikkje lesa versjonen av WinFsp. Installer nyaste versjon frå " + DOWNLOAD + " .");
        }
        if (version.get().compareTo(LAST_VULNERABLE) <= 0) {
            return Optional.of("WinFsp " + version.get() + " har eit kjent tryggleikshol (CVE-2026-7162). "
                    + "Oppgrader til nyaste versjon frå " + DOWNLOAD + " .");
        }
        return Optional.empty();
    }

    static Path library() {
        String dll = System.getProperty("os.arch", "").toLowerCase().contains("aarch64") ? "winfsp-a64.dll" : "winfsp-x64.dll";
        Path fallback = Path.of("C:\\Program Files (x86)\\WinFsp");
        Path directory;
        try {
            directory = new Registry().readString(Registry.HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\WinFsp", "InstallDir")
                    .map(Path::of).orElse(fallback);
        } catch (InvalidPathException e) {
            directory = fallback;
        }
        return directory.resolve("bin").resolve(dll);
    }

    static Optional<Version> fileVersion(Path file) {
        SymbolLookup lib = Native.systemLibrary("version.dll");
        MethodHandle sizeOf = Native.function(lib, "GetFileVersionInfoSizeW", FunctionDescriptor.of(INT, PTR, PTR));
        MethodHandle read = Native.function(lib, "GetFileVersionInfoW", FunctionDescriptor.of(INT, PTR, INT, INT, PTR));
        MethodHandle query = Native.function(lib, "VerQueryValueW", FunctionDescriptor.of(INT, PTR, PTR, PTR, PTR));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = Native.wide(arena, file.toString());
            int size = (int) sizeOf.invokeExact(name, MemorySegment.NULL);
            if (size <= 0) {
                return Optional.empty();
            }
            MemorySegment data = arena.allocate(size, 8);
            MemorySegment pointer = arena.allocate(PTR);
            MemorySegment length = arena.allocate(INT);
            if ((int) read.invokeExact(name, 0, size, data) == 0
                    || (int) query.invokeExact(data, Native.wide(arena, "\\"), pointer, length) == 0
                    || length.get(INT, 0) < 52) {
                return Optional.empty();
            }
            // VS_FIXEDFILEINFO: dwFileVersionMS på byte 8, dwFileVersionLS på byte 12.
            MemorySegment info = pointer.get(PTR, 0).reinterpret(52);
            int high = info.get(INT, 8);
            int low = info.get(INT, 12);
            return Optional.of(new Version(high >>> 16, high & 0xFFFF, low >>> 16));
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }
}
