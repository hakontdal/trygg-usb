package no.tryggusb.windows;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.IntSupplier;

import org.cryptomator.frontend.fuse.mount.WinFspMountProvider;
import org.cryptomator.frontend.fuse.mount.WinFspNetworkMountProvider;
import org.cryptomator.integrations.mount.Mount;
import org.cryptomator.integrations.mount.MountFailedException;
import org.cryptomator.integrations.mount.MountService;
import org.cryptomator.integrations.mount.UnmountFailedException;

import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.VolumeMounter;

/** Viser det opne filsystemet som ein disk gjennom WinFsp og biblioteket til Cryptomator. */
final class WinFspMounter implements VolumeMounter {

    /** Start med -Dtryggusb.mount=network for å prøva nettverksdisk dersom lokal disk gir trøbbel. */
    static final String MODE_PROPERTY = "tryggusb.mount";
    /** Ekstra monteringsval til feilsøking, t.d. -Dtryggusb.mount.flags=-oFileInfoTimeout=0 */
    static final String FLAGS_PROPERTY = "tryggusb.mount.flags";
    /** T for Trygg først. Deretter bakfrå, fordi Windows sjølv deler ut bokstavar framanfrå. */
    private static final String LETTERS = "TZYXWVUSRQPONMLKJIHGFED";

    private final IntSupplier driveMask;

    WinFspMounter(IntSupplier driveMask) {
        this.driveMask = driveMask;
    }

    @Override
    public boolean isAvailable() {
        return problem().isEmpty();
    }

    @Override
    public String unavailableReason() {
        return problem().orElse("");
    }

    private static Optional<String> problem() {
        if (!Native.isWindows()) {
            return Optional.of("WinFsp finst berre på Windows.");
        }
        try {
            return WinFspInstallation.problem();
        } catch (RuntimeException | LinkageError e) {
            return Optional.of("Kunne ikkje kontrollera WinFsp: " + e.getMessage());
        }
    }

    @Override
    public MountedVolume mount(MountRequest request) throws MountException {
        Optional<String> problem = problem();
        if (problem.isPresent()) {
            throw new MountException(problem.get());
        }
        MountService service = "network".equals(System.getProperty(MODE_PROPERTY))
                ? new WinFspNetworkMountProvider() : new WinFspMountProvider();
        MountFailedException last = null;
        int tried = 0;
        // Ein annan prosess kan ta bokstaven mellom sjekken og monteringa. Prøv då den neste ledige.
        for (int i = 0; i < LETTERS.length() && tried < 3; i++) {
            char letter = LETTERS.charAt(i);
            if (!isFree(driveMask.getAsInt(), letter)) {
                continue;
            }
            tried++;
            Path mountPoint = Path.of(letter + ":\\");
            try {
                Mount mount = service.forFileSystem(request.root())
                        .setMountpoint(mountPoint)
                        .setVolumeName(safeVolumeName(request.volumeName()))
                        .setFileSystemName("TryggUSB")
                        .setMountFlags(service.getDefaultMountFlags() + " " + permissionFlag(request.readOnly())
                                + " " + System.getProperty(FLAGS_PROPERTY, ""))
                        .mount();
                return new Mounted(mount, mountPoint);
            } catch (MountFailedException e) {
                last = e;
            }
        }
        if (last != null) {
            throw new MountException("WinFsp kunne ikkje opna disken: " + last.getMessage(), last);
        }
        throw new MountException("Det finst ingen ledig stasjonsbokstav.");
    }

    static boolean isFree(int mask, char letter) {
        return (mask & (1 << (letter - 'A'))) == 0;
    }

    /**
     * Berre brukaren som låste opp får tilgang. Andre lokale kontoar får ingen rettar.
     * Lesevern blir sett her og ikkje med setReadOnly(), fordi biblioteket då opnar for lesing for alle.
     */
    static String permissionFlag(boolean readOnly) {
        return readOnly ? "-oumask=0277" : "-oumask=0077";
    }

    /**
     * Namnet kjem frå USB-eininga og kan vera endra av ein angripar. Det hamnar i ei liste med
     * monteringsval der komma skil vala, så berre bokstavar, tal, mellomrom, bindestrek og understrek slepp gjennom.
     */
    static String safeVolumeName(String name) {
        String clean = name == null ? "" : name.replaceAll("[^\\p{L}\\p{N} _-]", "").strip();
        if (clean.isEmpty()) {
            return "TryggUSB";
        }
        int end = clean.offsetByCodePoints(0, Math.min(32, clean.codePointCount(0, clean.length())));
        return clean.substring(0, end).strip();
    }

    private static final class Mounted implements MountedVolume {
        private final Mount mount;
        private final Path mountPoint;
        private boolean unmounted;

        Mounted(Mount mount, Path mountPoint) {
            this.mount = mount;
            this.mountPoint = mountPoint;
        }

        @Override
        public Path mountPoint() {
            return mountPoint;
        }

        @Override
        public synchronized void unmount() throws MountException {
            if (unmounted) {
                return;
            }
            try {
                mount.unmount();
                finish();
            } catch (UnmountFailedException e) {
                throw new MountException("Filer på disken er i bruk. Lukk dei og prøv igjen.", e);
            }
        }

        @Override
        public synchronized void unmountForced() throws MountException {
            if (unmounted) {
                return;
            }
            try {
                mount.unmountForced();
                finish();
            } catch (UnmountFailedException e) {
                throw new MountException("Kunne ikkje kopla frå disken: " + e.getMessage(), e);
            }
        }

        private void finish() throws UnmountFailedException {
            unmounted = true;
            try {
                mount.close();
            } catch (IOException e) {
                throw new UnmountFailedException(e);
            }
        }

        @Override
        public void close() {
            try {
                unmount();
            } catch (MountException e) {
                try {
                    unmountForced();
                } catch (MountException forced) {
                    forced.addSuppressed(e);
                    throw new IllegalStateException(forced.getMessage(), forced);
                }
            }
        }
    }
}
