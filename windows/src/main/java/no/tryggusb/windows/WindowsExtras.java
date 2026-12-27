package no.tryggusb.windows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import no.tryggusb.core.platform.PlatformExtras;
import no.tryggusb.core.platform.UsbVolume;

/** Utløysing, start ved innlogging og låsing før dvale. */
final class WindowsExtras implements PlatformExtras {

    /** Startprogrammet set denne til full sti til TryggUSB.exe. */
    static final String LAUNCHER_PROPERTY = "tryggusb.launcher";
    /** Eige argument, slik at vindauget ikkje sprett opp ved innlogging. */
    static final String BACKGROUND_ARGUMENT = "--bakgrunn";
    private static final String RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String RUN_NAME = "TryggUSB";

    private final Volumes volumes;
    private final PollingUsbWatcher watcher;

    WindowsExtras(Volumes volumes, PollingUsbWatcher watcher) {
        this.volumes = volumes;
        this.watcher = watcher;
    }

    /** Etter dvale blir einingane melde på nytt. Då opnar dei seg att når brukaren har låst opp skjermen. */
    @Override
    public void onSuspend(Runnable lockAll) {
        SuspendListener.register(lockAll, watcher::reannounce);
    }

    /** Eksterne SSD-ar melder seg som faste diskar. Dei må løysast ut med ikonet i Windows. */
    @Override
    public boolean canEject(UsbVolume volume) {
        return volumes.driveType(letter(volume)) == Volumes.DRIVE_REMOVABLE;
    }

    @Override
    public void eject(UsbVolume volume) throws IOException {
        watcher.scanLock().lock();
        try {
            char letter = letter(volume);
            // Bokstaven kan høyra til ein annan disk no. Sjekk at det er same volum.
            if (volumes.volumeGuid(letter).filter(volume.id()::equals).isEmpty()) {
                throw new IOException("USB-eininga er alt kopla frå.");
            }
            volumes.eject(letter);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Utløysinga vart avbroten", e);
        } finally {
            watcher.scanLock().unlock();
        }
    }

    @Override
    public boolean autostartSupported() {
        return launcher() != null;
    }

    @Override
    public boolean autostartEnabled() {
        return new Registry().readString(Registry.HKEY_CURRENT_USER, RUN_KEY, RUN_NAME)
                .filter(command -> command.equalsIgnoreCase(command(launcher()))).isPresent();
    }

    @Override
    public void setAutostart(boolean on) throws IOException {
        Registry registry = new Registry();
        if (!on) {
            registry.deleteUserValue(RUN_KEY, RUN_NAME);
            return;
        }
        Path launcher = launcher();
        if (launcher == null) {
            throw new IOException("Start TryggUSB med TryggUSB.exe for å bruka dette valet.");
        }
        registry.writeUserString(RUN_KEY, RUN_NAME, command(launcher));
    }

    private static String command(Path launcher) {
        return "\"" + launcher + "\" " + BACKGROUND_ARGUMENT;
    }

    private static Path launcher() {
        String value = System.getProperty(LAUNCHER_PROPERTY);
        return value != null && Files.isRegularFile(Path.of(value)) ? Path.of(value) : null;
    }

    private static char letter(UsbVolume volume) {
        return volume.root().toString().charAt(0);
    }
}
