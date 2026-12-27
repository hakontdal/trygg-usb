package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;

class PollingUsbWatcherTest {

    private static final UsbVolume E = new UsbVolume("guid-1", Path.of("E"), "Pinne");
    private static final UsbVolume F = new UsbVolume("guid-2", Path.of("F"), "SSD");

    private final Map<String, UsbVolume> connected = new HashMap<>();
    private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final UsbWatcher.Listener listener = new UsbWatcher.Listener() {
        @Override
        public void attached(UsbVolume volume) {
            events.add("+" + volume.id() + volume.root());
        }

        @Override
        public void detached(UsbVolume volume) {
            events.add("-" + volume.id() + volume.root());
        }
    };

    private volatile boolean unlocked = true;

    private void plug(UsbVolume volume) {
        connected.put(volume.id(), volume);
    }

    private List<String> drain() {
        List<String> out = new ArrayList<>();
        events.drainTo(out);
        out.sort(null);
        return out;
    }

    private PollingUsbWatcher manual() throws Exception {
        // Første oppslag kjem frå start(). Deretter styrer testen sjølv.
        PollingUsbWatcher watcher = new PollingUsbWatcher(() -> Map.copyOf(connected), () -> { }, () -> unlocked, 1_000_000);
        plug(new UsbVolume("first", Path.of("X"), ""));
        watcher.start(listener);
        assertEquals("+firstX", events.poll(5, TimeUnit.SECONDS));
        return watcher;
    }

    @Test
    void severalDrivesComeAndGo() throws Exception {
        try (PollingUsbWatcher watcher = manual()) {
            plug(E);
            plug(F);
            watcher.poll();
            assertEquals(List.of("+guid-1E", "+guid-2F"), drain());
            connected.remove("guid-1");
            watcher.poll();
            assertEquals(List.of(), drain());
            watcher.poll();
            assertEquals(List.of("-guid-1E"), drain());
            plug(E);
            watcher.poll();
            assertEquals(List.of("+guid-1E"), drain());
        }
    }

    @Test
    void oneMissedPollIsIgnored() throws Exception {
        try (PollingUsbWatcher watcher = manual()) {
            plug(E);
            watcher.poll();
            for (int i = 0; i < 3; i++) {
                connected.remove("guid-1");
                watcher.poll();
                plug(E);
                watcher.poll();
            }
            assertEquals(List.of("+guid-1E"), drain());
        }
    }

    @Test
    void newDriveLetterIsReportedAsNewDrive() throws Exception {
        try (PollingUsbWatcher watcher = manual()) {
            plug(E);
            watcher.poll();
            plug(new UsbVolume("guid-1", Path.of("G"), "Pinne"));
            watcher.poll();
            assertEquals(List.of("+guid-1E", "+guid-1G", "-guid-1E"), drain());
        }
    }

    @Test
    void waitsUntilScreenIsUnlocked() throws Exception {
        try (PollingUsbWatcher watcher = manual()) {
            unlocked = false;
            plug(E);
            watcher.poll();
            assertEquals(List.of(), drain());
            unlocked = true;
            watcher.poll();
            assertEquals(List.of("+guid-1E"), drain());
            unlocked = false;
            connected.remove("guid-1");
            watcher.poll();
            watcher.poll();
            assertEquals(List.of("-guid-1E"), drain());
        }
    }

    @Test
    void drivesAreReportedAgainAfterSleep() throws Exception {
        try (PollingUsbWatcher watcher = manual()) {
            unlocked = false;
            watcher.reannounce();
            watcher.poll();
            assertEquals(List.of("-firstX"), drain());
            unlocked = true;
            watcher.poll();
            assertEquals(List.of("+firstX"), drain());
        }
    }
}
