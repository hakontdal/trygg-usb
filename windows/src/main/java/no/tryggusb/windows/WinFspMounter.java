package no.tryggusb.windows;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;

import org.cryptomator.frontend.fuse.FileNameTranscoder;
import org.cryptomator.frontend.fuse.FuseNioAdapter;
import org.cryptomator.frontend.fuse.ReadWriteAdapter;
import org.cryptomator.jfuse.api.Fuse;
import org.cryptomator.jfuse.api.FuseBuilder;
import org.cryptomator.jfuse.api.FuseMountFailedException;

import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.VolumeMounter;

/** Viser det opne filsystemet som ein disk gjennom WinFsp og biblioteket til Cryptomator. */
final class WinFspMounter implements VolumeMounter {

    /** Start med -Dtryggusb.mount=network for å prøva nettverksdisk dersom lokal disk gir trøbbel. */
    static final String MODE_PROPERTY = "tryggusb.mount";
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
        FuseMountFailedException last = null;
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
                return mountAt(mountPoint, request);
            } catch (FuseMountFailedException e) {
                last = e;
            }
        }
        if (last != null) {
            throw new MountException("WinFsp kunne ikkje opna disken: " + last.getMessage(), last);
        }
        throw new MountException("Det finst ingen ledig stasjonsbokstav.");
    }

    /**
     * Same oppsett som WinFspMountProvider i fuse-nio-adapter, men med filindeksar.
     * Biblioteket har ingen måte å leggja til {@link FileIndexOperations} på.
     */
    private static MountedVolume mountAt(Path mountPoint, MountRequest request) throws FuseMountFailedException {
        String name = safeVolumeName(request.volumeName());
        List<String> flags = new ArrayList<>(List.of("-ouid=-1", "-ogid=-1", permissionFlag(request.readOnly()),
                "-oExactFileSystemName=TryggUSB", "-ovolname=" + name));
        if ("network".equals(System.getProperty(MODE_PROPERTY))) {
            flags.add("-oUNC=/localhost/" + UUID.randomUUID() + "/" + name);
        }
        FuseBuilder builder = Fuse.builder();
        builder.setLibraryPath(WinFspInstallation.library().toString());
        // Utvida attributt er slått av, slik Cryptomator gjer på Windows (fuse-nio-adapter, sak 86).
        FuseNioAdapter adapter = ReadWriteAdapter.create(builder.errno(), request.root(),
                FuseNioAdapter.DEFAULT_MAX_FILENAMELENGTH, FileNameTranscoder.transcoder(), false);
        Fuse fuse = builder.build(FileIndexOperations.wrap(adapter));
        try {
            fuse.mount("tryggusb", mountPoint, flags.toArray(String[]::new));
        } catch (FuseMountFailedException e) {
            try {
                fuse.close();
            } catch (TimeoutException timeout) {
                e.addSuppressed(timeout);
            }
            throw e;
        }
        return new Mounted(fuse, adapter, mountPoint);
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
        private final Fuse fuse;
        private final FuseNioAdapter adapter;
        private final Path mountPoint;
        private boolean unmounted;

        Mounted(Fuse fuse, FuseNioAdapter adapter, Path mountPoint) {
            this.fuse = fuse;
            this.adapter = adapter;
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
            if (adapter.isInUse()) {
                throw new MountException("Filer på disken er i bruk. Lukk dei og prøv igjen.");
            }
            unmountForced();
        }

        @Override
        public synchronized void unmountForced() throws MountException {
            if (unmounted) {
                return;
            }
            try {
                fuse.close();
                unmounted = true;
                adapter.close();
            } catch (TimeoutException | IOException e) {
                throw new MountException("Kunne ikkje kopla frå disken heilt: " + e.getClass().getSimpleName(), e);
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
