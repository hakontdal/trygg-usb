package no.tryggusb.windows;

import java.nio.file.Path;
import java.util.Optional;

import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.PlatformExtras;
import no.tryggusb.core.platform.UsbWatcher;
import no.tryggusb.core.platform.VolumeMounter;

/** Inngangen til Windows-delen. Blir funnen av kjernen gjennom ServiceLoader. */
public final class WindowsPlatform implements Platform {

    private static final long POLL_MILLIS = 1000;

    private final MachineKeyProvider machineKeys = new TpmMachineKeyProvider();
    private Volumes volumes;
    private PollingUsbWatcher watcher;

    @Override
    public String id() {
        return "windows";
    }

    @Override
    public boolean isSupported() {
        return Native.isWindows() && "64".equals(System.getProperty("sun.arch.data.model"));
    }

    @Override
    public String machineName() {
        String name = System.getenv("COMPUTERNAME");
        return name == null || name.isBlank() ? "Windows-PC" : name;
    }

    @Override
    public Path stateDirectory() {
        String local = System.getenv("LOCALAPPDATA");
        return local == null || local.isBlank()
                ? Path.of(System.getProperty("user.home"), "AppData", "Local", "TryggUSB")
                : Path.of(local, "TryggUSB");
    }

    @Override
    public MachineKeyProvider machineKeys() {
        return machineKeys;
    }

    @Override
    public VolumeMounter mounter() {
        return new WinFspMounter(volumes()::driveMask);
    }

    @Override
    public UsbWatcher usbWatcher() {
        return watcher();
    }

    @Override
    public Optional<PlatformExtras> extras() {
        return isSupported() ? Optional.of(new WindowsExtras(volumes(), watcher())) : Optional.empty();
    }

    private synchronized Volumes volumes() {
        if (volumes == null) {
            volumes = new Volumes();
        }
        return volumes;
    }

    private synchronized PollingUsbWatcher watcher() {
        if (watcher == null) {
            Volumes v = volumes();
            watcher = new PollingUsbWatcher(new UsbScanner.Windows(v), v::suppressMediaDialogs,
                    new ScreenLock()::isUnlocked, POLL_MILLIS);
        }
        return watcher;
    }
}
