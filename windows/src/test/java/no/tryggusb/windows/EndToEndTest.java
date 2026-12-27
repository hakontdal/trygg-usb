package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import no.tryggusb.core.DriveStatus;
import no.tryggusb.core.PreparedRecovery;
import no.tryggusb.core.TryggUsb;
import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;
import no.tryggusb.core.platform.VolumeMounter;

/**
 * Heile vegen på Windows: ny eining, filer inn, dra ut, set inn att, ny maskin med gjenopprettingsord.
 * Nøkkeldelen er den ekte koden. «USB-eininga» er ei vanleg mappe. Er WinFsp installert, går filene gjennom
 * den ekte disken.
 */
@EnabledOnOs(OS.WINDOWS)
class EndToEndTest {

    private static final String SECRET = "Dette skal aldri liggja ope på pinnen";

    @TempDir
    Path temp;

    private final class TestPlatform implements Platform {
        private final Map<String, UsbVolume> plugged = new ConcurrentHashMap<>();
        private final PollingUsbWatcher watcher = new PollingUsbWatcher(() -> Map.copyOf(plugged), () -> { }, () -> true, 50);
        private final MachineKeyProvider keys;
        private final Path state;
        private volatile Path mounted;

        TestPlatform(String name) {
            state = temp.resolve("tilstand-" + name);
            String fake = System.getProperty("tryggusb.test.ncrypt");
            keys = fake == null ? new TpmMachineKeyProvider()
                    : new TpmMachineKeyProvider(() -> new NCrypt(SymbolLookup.libraryLookup(Path.of(fake), Arena.global())));
        }

        @Override
        public String id() {
            return "windows";
        }

        @Override
        public boolean isSupported() {
            return true;
        }

        @Override
        public String machineName() {
            return "Testmaskin";
        }

        @Override
        public Path stateDirectory() {
            return state;
        }

        @Override
        public MachineKeyProvider machineKeys() {
            return keys;
        }

        @Override
        public UsbWatcher usbWatcher() {
            return watcher;
        }

        /** Ekte WinFsp når det er installert, elles blir rota i det opne filsystemet brukt direkte. */
        @Override
        public VolumeMounter mounter() {
            WinFspMounter real = new WinFspMounter(new Volumes()::driveMask);
            boolean winFsp = real.isAvailable();
            return new VolumeMounter() {
                @Override
                public boolean isAvailable() {
                    return true;
                }

                @Override
                public String unavailableReason() {
                    return "";
                }

                @Override
                public MountedVolume mount(MountRequest request) throws MountException {
                    MountedVolume disk = winFsp ? real.mount(request) : null;
                    mounted = winFsp ? disk.mountPoint() : request.root();
                    return new MountedVolume() {
                        @Override
                        public Path mountPoint() {
                            return winFsp ? disk.mountPoint() : Path.of("T:\\");
                        }

                        @Override
                        public void unmount() throws MountException {
                            if (winFsp) {
                                disk.unmount();
                            }
                            mounted = null;
                        }

                        @Override
                        public void unmountForced() throws MountException {
                            if (winFsp) {
                                disk.unmountForced();
                            }
                            mounted = null;
                        }

                        @Override
                        public void close() {
                            if (winFsp) {
                                disk.close();
                            }
                            mounted = null;
                        }
                    };
                }
            };
        }
    }

    private static final class Quiet implements TryggUsb.Listener {
        @Override
        public void driveChanged(DriveStatus status) {
        }

        @Override
        public void driveRemoved(DriveStatus status) {
        }
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "Venta forgjeves på: " + what);
            Thread.sleep(20);
        }
    }

    private static List<String> confirm(PreparedRecovery recovery, List<String> words) {
        return recovery.confirmPositions().stream().map(i -> words.get(i - 1)).toList();
    }

    private void assertNothingReadable(Path stick) throws IOException {
        byte[] needle = SECRET.getBytes(StandardCharsets.UTF_8);
        try (Stream<Path> files = Files.walk(stick)) {
            for (Path file : files.toList()) {
                assertFalse(file.toString().contains("hemmeleg"), "Filnamnet ligg ope");
                if (Files.isRegularFile(file)) {
                    String raw = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                    assertFalse(raw.contains(new String(needle, StandardCharsets.ISO_8859_1)), "Innhaldet ligg ope i " + file);
                }
            }
        }
    }

    @Test
    void createUsePullOutAndEnrollSecondMachine() throws Exception {
        Path stick = Files.createDirectory(temp.resolve("pinne"));
        UsbVolume volume = new UsbVolume("volum-1", stick, "PINNE");
        TestPlatform first = new TestPlatform("a");
        assumeTrue(first.keys.isAvailable(), () -> first.keys.unavailableReason());
        List<String> words;

        try (TryggUsb app = new TryggUsb(first)) {
            app.start(new Quiet());
            first.plugged.put(volume.id(), volume);
            await("ny pinne", () -> state(app) == DriveStatus.State.NOT_TRYGGUSB);
            try (PreparedRecovery recovery = app.prepareCreate(volume.id())) {
                words = List.copyOf(recovery.words());
                assertEquals(24, words.size());
                recovery.commit(confirm(recovery, words));
            }
            await("open disk", () -> first.mounted != null);
            Files.createDirectory(first.mounted.resolve("mappe"));
            Files.writeString(first.mounted.resolve("mappe").resolve("hemmeleg.txt"), SECRET);

            first.plugged.clear();
            await("låst etter utdraging", () -> first.mounted == null);
            assertNothingReadable(stick);

            first.plugged.put(volume.id(), volume);
            await("automatisk opplåsing", () -> first.mounted != null);
            assertEquals(SECRET, Files.readString(first.mounted.resolve("mappe").resolve("hemmeleg.txt")));
        }
        assertEquals(null, first.mounted);

        TestPlatform second = new TestPlatform("b");
        try (TryggUsb app = new TryggUsb(second)) {
            app.start(new Quiet());
            second.plugged.put(volume.id(), volume);
            await("ukjend maskin", () -> state(app) == DriveStatus.State.UNKNOWN_MACHINE);
            assertEquals(null, second.mounted);
            app.enroll(volume.id(), String.join(" ", words));
            if (second.mounted == null) {
                app.unlock(volume.id(), false, false);
            }
            await("open på ny maskin", () -> second.mounted != null);
            assertEquals(SECRET, Files.readString(second.mounted.resolve("mappe").resolve("hemmeleg.txt")));
        }
        deleteTestKeys(first);
        deleteTestKeys(second);
    }

    private static DriveStatus.State state(TryggUsb app) {
        return app.drives().isEmpty() ? null : app.drives().getFirst().state();
    }

    /** På ei maskin med ekte TPM skal testen ikkje leggja att nøklar. */
    private static void deleteTestKeys(TestPlatform platform) throws Exception {
        try (Stream<Path> files = Files.walk(platform.state)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                var matcher = java.util.regex.Pattern.compile("TryggUSB\\.m\\.[A-Za-z0-9_-]+")
                        .matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                while (matcher.find()) {
                    platform.keys.delete(matcher.group());
                }
            }
        }
    }
}
