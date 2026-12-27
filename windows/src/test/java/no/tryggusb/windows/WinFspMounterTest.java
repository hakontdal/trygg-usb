package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import no.tryggusb.windows.WinFspInstallation.Version;

class WinFspMounterTest {

    @Test
    void volumeNameCannotAddMountOptions() {
        assertEquals("Pinneuid0", WinFspMounter.safeVolumeName("Pinne,uid=0"));
        assertEquals("Årsrapport 2026", WinFspMounter.safeVolumeName("Årsrapport 2026"));
        assertEquals("TryggUSB", WinFspMounter.safeVolumeName(",,=\n"));
        assertEquals("TryggUSB", WinFspMounter.safeVolumeName(null));
        assertEquals(32, WinFspMounter.safeVolumeName("x".repeat(100)).length());
    }

    @Test
    void onlyOwnerGetsAccess() {
        assertEquals("-oumask=0077", WinFspMounter.permissionFlag(false));
        assertEquals("-oumask=0277", WinFspMounter.permissionFlag(true));
    }

    @Test
    void freeLetters() {
        int onlyC = 1 << 2;
        assertFalse(WinFspMounter.isFree(onlyC, 'C'));
        assertTrue(WinFspMounter.isFree(onlyC, 'Z'));
    }

    @Test
    void vulnerableWinFspIsRefused() {
        assertTrue(WinFspInstallation.assess(Optional.of(new Version(2, 1, 25156))).isPresent());
        assertTrue(WinFspInstallation.assess(Optional.of(new Version(2, 2, 26112))).isPresent());
        assertTrue(WinFspInstallation.assess(Optional.empty()).isPresent());
        assertTrue(WinFspInstallation.assess(Optional.of(new Version(2, 2, 26323))).isEmpty());
        assertTrue(WinFspInstallation.assess(Optional.of(new Version(3, 0, 1))).isEmpty());
    }
}
