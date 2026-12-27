package no.tryggusb.windows;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;

/**
 * Ser etter USB-volum éin gong i sekundet.
 *
 * <p>Alternativet er Windows-meldinga WM_DEVICECHANGE, men ho krev eit eige vindauge og meldingsløkke
 * og kjem ofte før filsystemet er klart. Eit oppslag i sekundet er enklare og toler dvale og tapte meldingar.
 */
final class PollingUsbWatcher implements UsbWatcher {

    private static final Logger LOG = System.getLogger(PollingUsbWatcher.class.getName());
    /** Eit volum må vera borte i to oppslag på rad, så ein kort lesefeil ikkje låser disken. */
    private static final int MISSES_BEFORE_DETACH = 2;

    private final UsbScanner scanner;
    private final Runnable threadSetup;
    private final long intervalMillis;
    private final Map<String, UsbVolume> attached = new HashMap<>();
    private final Map<String, Integer> misses = new HashMap<>();
    private final ReentrantLock scanLock = new ReentrantLock();
    private ScheduledExecutorService executor;
    private Listener listener;

    PollingUsbWatcher(UsbScanner scanner, Runnable threadSetup, long intervalMillis) {
        this.scanner = scanner;
        this.threadSetup = threadSetup;
        this.intervalMillis = intervalMillis;
    }

    @Override
    public synchronized void start(Listener listener) {
        if (executor != null) {
            throw new IllegalStateException("start() kan berre kallast éin gong");
        }
        this.listener = listener;
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(() -> {
                threadSetup.run();
                task.run();
            }, "tryggusb-usb");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::poll, 0, intervalMillis, TimeUnit.MILLISECONDS);
    }

    /** Pausar oppslaga medan ein disk blir løyst ut. Elles kan vårt eige oppslag halda disken oppteken. */
    ReentrantLock scanLock() {
        return scanLock;
    }

    void poll() {
        scanLock.lock();
        try {
            Map<String, UsbVolume> now = scanner.scan();
            for (UsbVolume old : Map.copyOf(attached).values()) {
                UsbVolume current = now.get(old.id());
                if (current == null) {
                    int count = misses.merge(old.id(), 1, Integer::sum);
                    if (count >= MISSES_BEFORE_DETACH) {
                        detach(old);
                    }
                } else {
                    misses.remove(old.id());
                    if (!current.root().equals(old.root())) {
                        detach(old);
                    }
                }
            }
            for (UsbVolume volume : now.values()) {
                if (attached.putIfAbsent(volume.id(), volume) == null) {
                    listener.attached(volume);
                }
            }
        } catch (RuntimeException e) {
            // Eitt mislukka oppslag skal ikkje stoppa overvakinga.
            LOG.log(Level.WARNING, "USB-oppslag feila", e);
        } finally {
            scanLock.unlock();
        }
    }

    private void detach(UsbVolume volume) {
        attached.remove(volume.id());
        misses.remove(volume.id());
        listener.detached(volume);
    }

    @Override
    public synchronized void close() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
