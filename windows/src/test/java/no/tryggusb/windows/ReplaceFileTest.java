package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.cryptomator.cryptofs.CryptoFileSystemProperties;
import org.cryptomator.cryptofs.CryptoFileSystemProvider;
import org.cryptomator.cryptolib.api.Masterkey;

import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;

/**
 * Word og mange andre program lagrar ved å skriva ei ny fil og gi henne namnet til den gamle.
 * Etterpå skal lesing alltid gi det nye innhaldet. Kvart forsøk skriv ut kva som ligg på disken
 * under monteringa òg, slik at feil i mellomlageret kan skiljast frå tap av data.
 */
@EnabledOnOs(OS.WINDOWS)
class ReplaceFileTest {

    private static final int BIG = 4 * 1024 * 1024;

    @TempDir
    Path temp;

    @BeforeAll
    static void needsWinFsp() {
        WinFspMounter mounter = new WinFspMounter(new Volumes()::driveMask);
        assumeTrue(mounter.isAvailable(), mounter.unavailableReason());
    }

    @ParameterizedTest(name = "{0}, crypto={1}, readFirst={2}, wait={3} ms, how={4}, flags={5}")
    @CsvSource({
            "a, false, true, 0, replace, ''",
            "b, false, false, 0, replace, ''",
            "c, false, true, 3000, replace, ''",
            "d, false, true, 0, atomic, ''",
            "e, false, true, 0, delete, ''",
            "f, false, true, 0, replace, -oFileInfoTimeout=0",
            "g, false, true, 0, replace, -oFlushAndPurgeOnCleanup=1",
            "h, false, true, 0, replace, -odirect_io",
            "i, true, true, 0, replace, ''",
            "j, true, true, 0, atomic, ''",
            "k, true, true, 0, replace, -oFileInfoTimeout=0",
            "l, false, true, 0, dotnet, ''",
            "m, true, true, 0, overwrite, ''",
    })
    void newContentAfterReplace(String id, boolean crypto, boolean readFirst, long wait, String how, String flags) throws Exception {
        System.setProperty(WinFspMounter.FLAGS_PROPERTY, flags);
        Path backing = Files.createDirectory(temp.resolve("lager"));
        try (var vault = crypto ? open(backing) : null) {
            Path root = crypto ? vault.getPath("/") : backing;
            List<String> problems = new ArrayList<>();
            WinFspMounter mounter = new WinFspMounter(new Volumes()::driveMask);
            try (MountedVolume disk = mounter.mount(new MountRequest(root, "Byte av fil", "test", false))) {
                Path target = disk.mountPoint().resolve("stor.bin");
                Path source = disk.mountPoint().resolve("ny.tmp");
                byte[] old = new byte[BIG];
                Arrays.fill(old, (byte) 0xFF);
                Files.write(target, old);
                if (readFirst) {
                    check(problems, "før byte", old, target);
                }
                byte[] fresh = "nytt innhald".getBytes(StandardCharsets.UTF_8);
                switch (how) {
                    case "overwrite" -> Files.write(target, fresh);
                    case "dotnet" -> {
                        Files.write(source, fresh);
                        // ReplaceFileW, slik Office gjer det.
                        Process process = new ProcessBuilder("powershell", "-NoProfile", "-Command",
                                "[IO.File]::Replace('" + source + "','" + target + "',$null)").inheritIO().start();
                        process.waitFor(60, TimeUnit.SECONDS);
                        assertEquals(0, process.exitValue());
                    }
                    case "delete" -> {
                        Files.write(source, fresh);
                        Files.delete(target);
                        Files.move(source, target);
                    }
                    case "atomic" -> {
                        Files.write(source, fresh);
                        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
                    }
                    default -> {
                        Files.write(source, fresh);
                        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                Thread.sleep(wait);
                check(problems, "under, rett etter", fresh, root.resolve("stor.bin"));
                check(problems, "disk, rett etter", fresh, target);
                Thread.sleep(3000);
                check(problems, "disk, 3 s seinare", fresh, target);

                Path directory = Files.createDirectory(disk.mountPoint().resolve("små"));
                for (int i = 0; i < 200; i++) {
                    Files.writeString(directory.resolve("fil " + i), "innhald " + i);
                }
                int count = 0;
                try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                    for (Path file : files) {
                        count++;
                        check(problems, "lita " + file.getFileName(), file.getFileName().toString().replace("fil", "innhald").getBytes(StandardCharsets.UTF_8), file);
                    }
                }
                if (count != 200) {
                    problems.add("fann " + count + " små filer");
                }
            }
            check(problems, "under, etter fråkopling", "nytt innhald".getBytes(StandardCharsets.UTF_8), root.resolve("stor.bin"));
            print("RESULTAT " + id + " " + (problems.isEmpty() ? "OK" : problems));
            assertEquals(List.of(), problems);
        } finally {
            System.clearProperty(WinFspMounter.FLAGS_PROPERTY);
        }
    }

    private static java.nio.file.FileSystem open(Path directory) throws Exception {
        Masterkey key = Masterkey.generate(new java.security.SecureRandom());
        CryptoFileSystemProperties properties = CryptoFileSystemProperties.cryptoFileSystemProperties().withKeyLoader(id -> key.copy()).build();
        CryptoFileSystemProvider.initialize(directory, properties, java.net.URI.create("test:nokkel"));
        return CryptoFileSystemProvider.newFileSystem(directory, properties);
    }

    private static void check(List<String> problems, String what, byte[] expected, Path file) {
        try {
            byte[] actual = Files.readAllBytes(file);
            if (!Arrays.equals(expected, actual)) {
                int different = Arrays.mismatch(expected, actual);
                problems.add(what + ": " + actual.length + " byte (size=" + Files.size(file) + "), ulik frå " + different + ": "
                        + HexFormat.of().formatHex(Arrays.copyOfRange(actual, Math.min(different, actual.length), Math.min(different + 16, actual.length))));
            }
        } catch (IOException e) {
            problems.add(what + ": " + e);
        }
    }

    private static void print(String text) {
        new PrintStream(System.out, true, StandardCharsets.UTF_8).println(text);
    }
}
