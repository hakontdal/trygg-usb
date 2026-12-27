package no.tryggusb.windows;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.KeyAgreement;

import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.UsbVolume;

/**
 * Prøver kvar Windows-del for seg på ei ekte maskin. Brukar ein mellombels nøkkel og ei mellombels mappe,
 * og slettar begge etterpå. Skriv aldri til USB-einingar. Rapporten har ikkje brukarnamn, maskinnamn eller volumnamn.
 */
public final class Diagnose {

    private static final int BIG_FILE = 32 * 1024 * 1024;
    private static final int SMALL_FILES = 200;

    private final List<String> report = new ArrayList<>();
    private final PrintStream out;
    private int failed;

    private Diagnose(PrintStream out) {
        this.out = out;
    }

    public static void main(String[] args) throws Exception {
        Diagnose diagnose = new Diagnose(System.out);
        diagnose.run();
        Path file = args.length > 0 ? Path.of(args[0]) : null;
        if (file != null) {
            Files.write(file, diagnose.report, StandardCharsets.UTF_8);
            System.out.println();
            System.out.println("Rapporten ligg her: " + file.toAbsolutePath());
        }
        System.exit(diagnose.failed == 0 ? 0 : 1);
    }

    private interface Step {
        String run() throws Exception;
    }

    private void run() {
        line("TryggUSB sjekk, " + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + ", Java " + System.getProperty("java.version"));
        WindowsPlatform platform = new WindowsPlatform();
        if (!platform.isSupported()) {
            failed++;
            line("FEILA  TryggUSB krev 64-bits Windows");
            return;
        }
        Volumes volumes = new Volumes();
        volumes.suppressMediaDialogs();
        step("Maskinnøkkel i TPM", Diagnose::checkTpm);
        step("USB-lagring", () -> checkUsb(volumes));
        step("Varsel før dvale", () -> {
            SuspendListener.register(() -> { }, () -> { });
            return "Windows godtok registreringa";
        });
        step("WinFsp-disk", () -> checkMount(volumes));
        line(failed == 0 ? "RESULTAT: ALT I ORDEN" : "RESULTAT: " + failed + " DEL(AR) FEILA");
    }

    private void step(String name, Step step) {
        long start = System.nanoTime();
        try {
            String detail = step.run();
            line("OK     " + name + ": " + detail + " (" + (System.nanoTime() - start) / 1_000_000 + " ms)");
        } catch (Exception | LinkageError e) {
            failed++;
            line("FEILA  " + name + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                line("       " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            }
        }
    }

    private void line(String text) {
        report.add(text);
        out.println(text);
    }

    private static String checkTpm() throws Exception {
        TpmMachineKeyProvider provider = new TpmMachineKeyProvider();
        if (!provider.isAvailable()) {
            throw new MachineKeyException(provider.unavailableReason());
        }
        byte[] random = new byte[8];
        new SecureRandom().nextBytes(random);
        String kid = "sjekk." + HexFormat.of().formatHex(random);
        String ref = TpmMachineKeyProvider.KEY_PREFIX + kid;
        provider.create(kid).close();
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair peer = generator.generateKeyPair();
            byte[] prepend = {0, 0, 0, 1};
            byte[] append = "TryggUSB sjekk".getBytes(StandardCharsets.US_ASCII);
            long start = System.nanoTime();
            try (MachineKey key = provider.load(ref)) {
                byte[] fromTpm = key.deriveSha256((ECPublicKey) peer.getPublic(), prepend, append);
                long millis = (System.nanoTime() - start) / 1_000_000;
                KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
                agreement.init(peer.getPrivate());
                agreement.doPhase(key.publicKey(), true);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digest.update(prepend);
                digest.update(agreement.generateSecret());
                if (!Arrays.equals(digest.digest(append), fromTpm)) {
                    throw new MachineKeyException("TPM og programvare fekk ulikt svar");
                }
                return "TPM " + provider.tpmVersion() + ", nøkkel laga, henta att og brukt med rett svar. Opplåsing tok " + millis + " ms";
            }
        } finally {
            provider.delete(ref);
        }
    }

    private static String checkUsb(Volumes volumes) {
        List<String> found = new ArrayList<>();
        for (UsbVolume volume : new UsbScanner.Windows(volumes).scan().values()) {
            char letter = volume.root().toString().charAt(0);
            found.add(letter + ": " + (volumes.driveType(letter) == Volumes.DRIVE_REMOVABLE ? "minnepinne" : "ekstern disk"));
        }
        return found.isEmpty() ? "ingen tilkopla no. Kopla til ei USB-eining og køyr på nytt" : String.join(", ", found);
    }

    private static String checkMount(Volumes volumes) throws Exception {
        WinFspMounter mounter = new WinFspMounter(volumes::driveMask);
        if (!mounter.isAvailable()) {
            throw new MountException(mounter.unavailableReason());
        }
        Path backing = Files.createTempDirectory("tryggusb-sjekk");
        try {
            String access;
            char letter;
            try (MountedVolume disk = mounter.mount(new MountRequest(backing, "TryggUSB sjekk", "sjekk", false))) {
                Path root = disk.mountPoint();
                letter = root.toString().charAt(0);
                checkFiles(root);
                access = checkAccess(root);
                if (new UsbScanner.Windows(volumes).scan().values().stream().anyMatch(v -> v.root().equals(root))) {
                    throw new IOException("Vår eigen disk vart meld som USB-lagring");
                }
            }
            if (!WinFspMounter.isFree(volumes.driveMask(), letter)) {
                throw new IOException("Disken " + letter + ": vart ikkje borte etter låsing");
            }
            return "montert på " + letter + ":, store og små filer er i orden, og disken vart borte att. " + access;
        } finally {
            deleteTree(backing);
        }
    }

    private static void checkFiles(Path root) throws IOException {
        byte[] data = new byte[BIG_FILE];
        new SecureRandom().nextBytes(data);
        Path big = root.resolve("stor.bin");
        Files.write(big, data);
        if (!Arrays.equals(data, Files.readAllBytes(big))) {
            throw new IOException("Stor fil vart ikkje lik etter skriving og lesing");
        }
        Path directory = Files.createDirectory(root.resolve("Små filer æøå"));
        for (int i = 0; i < SMALL_FILES; i++) {
            Files.writeString(directory.resolve("fil " + i + ".txt"), "innhald " + i);
        }
        int count = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                byte[] content = Files.readAllBytes(file);
                if (!new String(content, StandardCharsets.UTF_8).startsWith("innhald ")) {
                    throw new IOException("Ei lita fil har feil innhald: " + describe(content));
                }
                count++;
            }
        }
        if (count != SMALL_FILES) {
            throw new IOException("Fann " + count + " av " + SMALL_FILES + " små filer");
        }
        // Word og liknande lagrar ved å gi ei ny fil namnet til den gamle.
        Path replacement = Files.writeString(root.resolve("ny.tmp"), "ny");
        if (Files.isSameFile(replacement, big)) {
            throw new IOException("Windows trur at to ulike filer er den same");
        }
        Files.move(replacement, big, StandardCopyOption.REPLACE_EXISTING);
        if (Files.exists(replacement)) {
            throw new IOException("Byte av fil gjorde ingenting");
        }
        byte[] content = Files.readAllBytes(big);
        if (!"ny".equals(new String(content, StandardCharsets.UTF_8))) {
            throw new IOException("Feil innhald etter byte av fil: " + describe(content));
        }
    }

    private static String describe(byte[] content) {
        return content.length + " byte, startar med " + HexFormat.of().formatHex(content, 0, Math.min(16, content.length));
    }

    /** Ser etter om vanlege brukarar på maskina har fått tilgang. Skriv ikkje ut namn. */
    private static String checkAccess(Path root) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(root.resolve("stor.bin"), AclFileAttributeView.class);
        if (view == null) {
            return "Rettane let seg ikkje lesa.";
        }
        long others = 0;
        for (AclEntry entry : view.getAcl()) {
            String name = entry.principal().getName();
            boolean trusted = entry.principal().equals(view.getOwner())
                    || name.endsWith("\\SYSTEM") || name.endsWith("\\Administrators") || name.endsWith("\\Administratorer");
            // Lesing av rettar og attributt er ufarleg. Innhald er READ_DATA og WRITE_DATA.
            boolean content = entry.permissions().contains(java.nio.file.attribute.AclEntryPermission.READ_DATA)
                    || entry.permissions().contains(java.nio.file.attribute.AclEntryPermission.WRITE_DATA);
            if (!trusted && content && entry.type() == AclEntryType.ALLOW) {
                others++;
            }
        }
        return others == 0 ? "Andre brukarar har ikkje tilgang." : "OBS: " + others + " andre brukarar eller grupper har tilgang.";
    }

    private static void deleteTree(Path directory) throws IOException {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                if (Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    deleteTree(child);
                } else {
                    Files.delete(child);
                }
            }
        }
        try {
            Files.delete(directory);
        } catch (DirectoryNotEmptyException e) {
            throw new IOException("Kunne ikkje rydda i den mellombelse mappa", e);
        }
    }
}
