package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Ufarlege kall mot det ekte Windows-API-et. */
@EnabledOnOs(OS.WINDOWS)
class WindowsApiTest {

    @Test
    void systemDriveIsFixedAndNotFree() {
        Volumes volumes = new Volumes();
        volumes.suppressMediaDialogs();
        assertFalse(WinFspMounter.isFree(volumes.driveMask(), 'C'));
        assertEquals(Volumes.DRIVE_FIXED, volumes.driveType('C'));
        assertTrue(volumes.volumeGuid('C').orElseThrow().startsWith("\\\\?\\Volume{"));
        assertTrue(volumes.label('C').isPresent());
        volumes.busType('C');
    }

    @Test
    void scanDoesNotFail() {
        new UsbScanner.Windows(new Volumes()).scan();
    }

    @Test
    void readsFileVersion() {
        Path kernel = Path.of(System.getenv("SystemRoot"), "System32", "kernel32.dll");
        assertTrue(WinFspInstallation.fileVersion(kernel).orElseThrow().major() >= 6);
        assertTrue(WinFspInstallation.fileVersion(Path.of("C:\\finst-ikkje.dll")).isEmpty());
    }

    @Test
    void autostartRoundTrip(@TempDir Path directory) throws Exception {
        WindowsExtras extras = new WindowsExtras(new Volumes(), null);
        boolean before = extras.autostartEnabled();
        org.junit.jupiter.api.Assumptions.assumeFalse(before, "Autostart er alt i bruk på denne kontoen");
        assertFalse(extras.autostartSupported());
        Path launcher = Files.createFile(directory.resolve("Trygg USB.exe"));
        System.setProperty(WindowsExtras.LAUNCHER_PROPERTY, launcher.toString());
        try {
            assertTrue(extras.autostartSupported());
            extras.setAutostart(true);
            assertTrue(extras.autostartEnabled());
            extras.setAutostart(false);
            assertFalse(extras.autostartEnabled());
            extras.setAutostart(false);
        } finally {
            System.clearProperty(WindowsExtras.LAUNCHER_PROPERTY);
        }
    }

    @Test
    void screenIsUnlockedDuringTests() {
        assertTrue(new ScreenLock().isUnlocked());
    }

    @Test
    void suspendRegistrationIsAccepted() {
        SuspendListener.register(() -> { }, () -> { });
    }

    @Test
    void platformStartsWithoutFailing() {
        WindowsPlatform platform = new WindowsPlatform();
        assertTrue(platform.isSupported());
        assertFalse(platform.machineName().isBlank());
        assertTrue(platform.stateDirectory().isAbsolute());
        assertTrue(platform.extras().isPresent());
        platform.mounter().unavailableReason();
        platform.machineKeys().unavailableReason();
    }
}
