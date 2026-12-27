// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.TryggUsbException.Code;
import no.tryggusb.core.testing.SoftwareKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Heile livsløpet til ei eining, med programvarenøklar i staden for brikke. */
class UsbDriveTest {

	/** Liksom-straumbrot. Error, slik at ingen vanleg feilhandtering fangar det. */
	static final class PowerCut extends Error {
	}

	static final class Machine {
		final Path home;
		final SoftwareKeys keys;
		final LocalStore local;
		final String name;

		Machine(Path home, String name) {
			this.home = home;
			this.name = name;
			this.keys = new SoftwareKeys(home.resolve("brikke"));
			this.local = new LocalStore(home);
		}

		UsbDrive drive(Path stick) {
			return new UsbDrive(stick, local, keys, name, "test");
		}

		UsbDrive drive(Path stick, int cutAfter) {
			var left = new int[]{cutAfter};
			return new UsbDrive(stick, local, keys, name, "test", () -> {
				if (left[0]-- == 0) {
					throw new PowerCut();
				}
			});
		}
	}

	@TempDir
	Path temp;
	Path stick;
	Machine a;
	Machine b;
	RecoveryKey recovery;

	@BeforeEach
	void setUp() throws Exception {
		stick = Files.createDirectory(temp.resolve("usb"));
		a = new Machine(temp.resolve("a"), "Maskin A");
		b = new Machine(temp.resolve("b"), "Maskin B");
		recovery = RecoveryKey.generate(new SecureRandom());
	}

	private String words() {
		return String.join(" ", recovery.words());
	}

	private static UsbDrive.Session open(Machine m, Path stick) throws TryggUsbException {
		return m.drive(stick).open(false, false, (d, t) -> {});
	}

	private static void write(Machine m, Path stick, String name, String text) throws Exception {
		try (var s = open(m, stick)) {
			Files.writeString(s.root().resolve(name), text);
		}
	}

	private static String read(Machine m, Path stick, String name) throws Exception {
		try (var s = open(m, stick)) {
			return Files.readString(s.root().resolve(name));
		}
	}

	private static TryggUsbException assertCode(Code code, org.junit.jupiter.api.function.Executable job) {
		var e = assertThrows(TryggUsbException.class, job);
		assertEquals(code, e.code(), e.getMessage());
		return e;
	}

	private String kidOf(Machine viewer, String name) throws TryggUsbException {
		return viewer.drive(stick).machines().stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow().kid();
	}

	static void copyTree(Path from, Path to) throws IOException {
		if (Files.exists(to)) {
			try (var old = Files.walk(to)) {
				for (var p : old.sorted(Comparator.reverseOrder()).toList()) {
					Files.delete(p);
				}
			}
		}
		try (var all = Files.walk(from)) {
			for (var p : all.toList()) {
				Files.copy(p, to.resolve(from.relativize(p).toString()), StandardCopyOption.COPY_ATTRIBUTES);
			}
		}
	}

	private long vaultDirs() throws IOException {
		try (var files = Files.list(stick.resolve("TryggUSB"))) {
			return files.filter(f -> f.getFileName().toString().startsWith("vault-")).count();
		}
	}

	@Test
	void opprettSkrivOgLes() throws Exception {
		assertFalse(a.drive(stick).isTryggUsb());
		a.drive(stick).create(recovery);
		assertTrue(a.drive(stick).isTryggUsb());
		assertTrue(a.drive(stick).isKnownHere());
		assertFalse(b.drive(stick).isKnownHere());
		write(a, stick, "hemmeleg.txt", "blåbærsyltetøy");
		assertEquals("blåbærsyltetøy", read(a, stick, "hemmeleg.txt"));

		// verken innhald, filnamn, maskinnamn eller offentlege nøklar skal liggja ope på eininga
		try (var files = Files.walk(stick)) {
			for (var f : files.filter(Files::isRegularFile).toList()) {
				var text = new String(Files.readAllBytes(f), java.nio.charset.StandardCharsets.ISO_8859_1);
				assertFalse(f.toString().contains("hemmeleg"));
				assertFalse(text.contains("syltet") || text.contains("Maskin A") || text.contains("hemmeleg"), f.toString());
			}
		}
		assertCode(Code.ALREADY_TRYGGUSB, () -> a.drive(stick).create(recovery));
		assertCode(Code.NO_ACCESS, () -> open(b, stick));
	}

	@Test
	void utanBrikkeSkjerIngenting() throws Exception {
		a.keys.available = false;
		assertCode(Code.KEY_UNAVAILABLE, () -> a.drive(stick).create(recovery));
		assertFalse(Files.exists(stick.resolve("TryggUSB")));
		a.keys.available = true;
		a.drive(stick).create(recovery);
		a.keys.available = false;
		assertCode(Code.KEY_UNAVAILABLE, () -> open(a, stick));
	}

	@Test
	void nyMaskinMedOrda() throws Exception {
		a.drive(stick).create(recovery);
		write(a, stick, "x", "frå A");
		assertCode(Code.WRONG_WORDS, () -> b.drive(stick).enroll(String.join(" ", RecoveryKey.generate(new SecureRandom()).words())));
		assertCode(Code.WRONG_WORDS, () -> b.drive(stick).enroll("abandon"));
		assertEquals(0, b.keys.count());

		var machines = b.drive(stick).enroll(words());
		assertEquals(3, machines.size());
		assertTrue(machines.stream().anyMatch(m -> m.name().equals("Maskin B") && m.thisMachine()));
		assertEquals("frå A", read(b, stick, "x"));
		write(b, stick, "y", "frå B");
		assertEquals("frå B", read(a, stick, "y"));
		assertEquals(a.drive(stick).keyWords(), b.drive(stick).keyWords());

		// same maskin ein gong til gir ny nøkkel, men ikkje dobbel oppføring
		assertEquals(3, b.drive(stick).enroll(words()).size());
		assertEquals(1, b.keys.count());
		assertEquals("frå B", read(b, stick, "y"));
	}

	@Test
	void gjenopprettingUtanGodkjendMaskin() throws Exception {
		a.drive(stick).create(recovery);
		write(a, stick, "x", "viktig");
		// A er borte. B har berre orda.
		b.drive(stick).enroll(words());
		assertEquals("viktig", read(b, stick, "x"));
		b.drive(stick).removeMachine(kidOf(b, "Maskin A"), (d, t) -> {});
		assertEquals("viktig", read(b, stick, "x"));
		assertCode(Code.NO_ACCESS, () -> open(a, stick));
	}

	@Test
	void fjernaMaskinMisterTilgangen() throws Exception {
		a.drive(stick).create(recovery);
		b.drive(stick).enroll(words());
		var time = FileTime.fromMillis(1_600_000_000_000L);
		var big = new byte[3 * 1024 * 1024 + 17];
		new Random(7).nextBytes(big);
		try (var s = open(a, stick)) {
			var dir = Files.createDirectories(s.root().resolve("mappe/under mappe/æøå"));
			Files.write(dir.resolve("stor.bin"), big);
			Files.writeString(dir.resolve("tom"), "");
			Files.writeString(s.root().resolve("n".repeat(200) + ".txt"), "langt namn");
			Files.setLastModifiedTime(dir.resolve("stor.bin"), time);
			Files.setLastModifiedTime(dir, time);
			Files.createDirectory(s.root().resolve("tom mappe"));
		}
		var before = temp.resolve("kopi");
		copyTree(stick, before);
		var oldWords = a.drive(stick).keyWords();
		var c = new Machine(temp.resolve("c"), "Maskin C");
		c.drive(stick).enroll(words());

		assertCode(Code.BAD_REQUEST, () -> a.drive(stick).removeMachine(kidOf(a, "Maskin A"), (d, t) -> {}));
		assertCode(Code.BAD_REQUEST, () -> a.drive(stick).removeMachine(kidOf(a, "Gjenoppretting"), (d, t) -> {}));
		var last = new long[2];
		a.drive(stick).removeMachine(kidOf(a, "Maskin B"), (d, t) -> {
			last[0] = d;
			last[1] = t;
		});
		assertEquals(last[1], last[0]);
		assertEquals(1, vaultDirs());
		assertNotEquals(oldWords, a.drive(stick).keyWords());
		assertCode(Code.NO_ACCESS, () -> open(b, stick));
		assertTrue(a.drive(stick).machines().stream().noneMatch(m -> m.name().equals("Maskin B")));
		try (var s = open(a, stick)) {
			var dir = s.root().resolve("mappe/under mappe/æøå");
			assertArrayEquals(big, Files.readAllBytes(dir.resolve("stor.bin")));
			assertEquals(0, Files.size(dir.resolve("tom")));
			assertEquals(time, Files.getLastModifiedTime(dir.resolve("stor.bin")));
			assertEquals(time, Files.getLastModifiedTime(dir));
			assertEquals("langt namn", Files.readString(s.root().resolve("n".repeat(200) + ".txt")));
			assertTrue(Files.isDirectory(s.root().resolve("tom mappe")));
		}

		// C var ikkje med på bytet og må spørja brukaren først
		var e = assertCode(Code.KEY_CHANGED, () -> open(c, stick));
		assertEquals(a.drive(stick).keyWords(), e.change().keyWords());
		assertEquals(3, e.change().machines().size());
		assertCode(Code.KEY_CHANGED, () -> open(c, stick));
		c.drive(stick).open(false, true, (d, t) -> {}).close();
		open(c, stick).close();

		// nokon legg tilbake den gamle kopien, der B framleis er med
		copyTree(before, stick);
		assertCode(Code.OLDER, () -> open(a, stick));
		try (var s = a.drive(stick).open(true, false, (d, t) -> {})) {
			assertTrue(s.readOnly());
			assertThrows(java.nio.file.ReadOnlyFileSystemException.class, () -> Files.writeString(s.root().resolve("ny"), "x"));
		}
		assertCode(Code.OLDER, () -> open(a, stick));
		// vegen ut når eininga likevel er rett: orda
		a.drive(stick).enroll(words());
		open(a, stick).close();
	}

	@Test
	void nyeGjenopprettingsord() throws Exception {
		a.drive(stick).create(recovery);
		write(a, stick, "x", "1");
		var fresh = RecoveryKey.generate(new SecureRandom());
		a.drive(stick).replaceRecovery(fresh, (d, t) -> {});
		assertCode(Code.WRONG_WORDS, () -> b.drive(stick).enroll(words()));
		b.drive(stick).enroll(String.join(" ", fresh.words()));
		assertEquals("1", read(b, stick, "x"));
	}

	@Test
	void forfalskaFilFråFjernaMaskin() throws Exception {
		// Ei fjerna maskin kjenner dei offentlege nøklane og kan laga ei fil som A kan opna.
		a.drive(stick).create(recovery);
		var machines = a.local.findByKid(Jwe.parse(Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb"))).kids()).orElseThrow();
		AccessContent content;
		try (var key = a.keys.load(machines.keyRef())) {
			content = AccessContent.fromJson(Jwe.parse(Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb"))).decrypt(machines.kid(), key::deriveSha256));
		}
		var evilKey = new byte[64];
		new SecureRandom().nextBytes(evilKey);
		var evil = AccessContent.VaultRef.create("vault-00000000deadbeef", evilKey);
		VaultFiles.create(stick.resolve("TryggUSB/vault-00000000deadbeef"), evilKey);

		// same teljar, ny nøkkel: blir avvist
		var same = new AccessContent(1, content.stickId(), content.gen(), evil, null, List.of(), content.recipients());
		var store = new AccessStore(stick.resolve("TryggUSB"), () -> {});
		store.writeBoth(Jwe.encrypt(same.toJson(), same.jweRecipients(), new SecureRandom()));
		assertCode(Code.DAMAGED, () -> open(a, stick));

		// høgare teljar: spør brukaren
		var higher = content.with(evil, null, List.of(), content.recipients());
		store.writeBoth(Jwe.encrypt(higher.toJson(), higher.jweRecipients(), new SecureRandom()));
		assertCode(Code.KEY_CHANGED, () -> open(a, stick));

		// maskinlista i headeren er ikkje den same som i innhaldet
		var hidden = content.with(content.current(), null, List.of(), content.recipients());
		var fewer = hidden.jweRecipients().stream().filter(r -> r.kid().startsWith("m.")).toList();
		store.writeBoth(Jwe.encrypt(hidden.toJson(), fewer, new SecureRandom()));
		assertCode(Code.DAMAGED, () -> open(a, stick));
	}

	@Test
	void forfalskaReservefilStengjerIkkjeUteGjenopprettinga() throws Exception {
		a.drive(stick).create(recovery);
		write(a, stick, "x", "1");
		var store = new AccessStore(stick.resolve("TryggUSB"), () -> {});
		var stranger = (java.security.interfaces.ECPublicKey) P256.generate().getPublic();
		var forged = List.of(new Jwe.Recipient("m.AAAAAAAAAAAAAAAAAAAAAA", stranger), new Jwe.Recipient("r.AAAAAAAAAAAAAAAAAAAAAA", stranger));
		store.writeBackup(Jwe.encrypt("{}".getBytes(), forged, new SecureRandom()));
		var main = Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb"));

		// truleg fjerna: nekta, men ingenting blir skrive eller sletta
		assertCode(Code.NO_ACCESS, () -> open(a, stick));
		assertArrayEquals(main, Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb")));
		assertEquals(1, a.keys.count());

		// ei .bak som orda opnar, men med ugyldig innhald, skal heller ikkje stoppa
		assertCode(Code.WRONG_WORDS, () -> b.drive(stick).enroll(String.join(" ", RecoveryKey.generate(new SecureRandom()).words())));
		b.drive(stick).enroll(words());
		assertEquals("1", read(b, stick, "x"));
		assertEquals("1", read(a, stick, "x"));
		store.writeBackup(Jwe.encrypt("{}".getBytes(), List.of(new Jwe.Recipient("r.AAAAAAAAAAAAAAAAAAAAAA", recovery.publicKey())), new SecureRandom()));
		b.drive(stick).enroll(words());
		assertEquals("1", read(b, stick, "x"));
		assertArrayEquals(Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb")), Files.readAllBytes(stick.resolve("TryggUSB/access.tryggusb.bak")));
	}

	@Test
	void éiØydelagdTilgangsfilBlirReparert() throws Exception {
		a.drive(stick).create(recovery);
		write(a, stick, "x", "1");
		var main = stick.resolve("TryggUSB/access.tryggusb");
		var backup = stick.resolve("TryggUSB/access.tryggusb.bak");
		var good = Files.readAllBytes(main);
		assertArrayEquals(good, Files.readAllBytes(backup));
		for (var broken : List.of(main, backup)) {
			Files.write(broken, java.util.Arrays.copyOf(good, good.length / 2));
			assertEquals("1", read(a, stick, "x"));
			assertArrayEquals(good, Files.readAllBytes(broken));
			Files.delete(broken);
			assertTrue(a.drive(stick).isTryggUsb());
			assertEquals("1", read(a, stick, "x"));
			assertArrayEquals(good, Files.readAllBytes(broken));
		}
		Files.write(main, new byte[0]);
		Files.write(backup, new byte[10]);
		assertCode(Code.DAMAGED, () -> open(a, stick));
		assertCode(Code.DAMAGED, () -> b.drive(stick).enroll(words()));
	}

	@Test
	void endraKvelvoppsettBlirAvvist() throws Exception {
		a.drive(stick).create(recovery);
		try (var files = Files.walk(stick)) {
			var config = files.filter(f -> f.endsWith("vault.cryptomator")).findFirst().orElseThrow();
			var token = Files.readString(config);
			Files.writeString(config, token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA"));
		}
		assertCode(Code.DAMAGED, () -> open(a, stick));
	}

	@Test
	void øydelagdFilStoppar_NøkkelbytetUtanTap() throws Exception {
		a.drive(stick).create(recovery);
		b.drive(stick).enroll(words());
		write(a, stick, "god", "god fil");
		Path cipher;
		try (var s = open(a, stick)) {
			Files.write(s.root().resolve("dårleg"), new byte[100_000]);
			cipher = ((org.cryptomator.cryptofs.CryptoFileSystem) s.fileSystem()).getCiphertextPath(s.root().resolve("dårleg"));
		}
		var bytes = Files.readAllBytes(cipher);
		bytes[bytes.length / 2] ^= 1;
		Files.write(cipher, bytes);
		var words = a.drive(stick).keyWords();
		assertCode(Code.DAMAGED, () -> a.drive(stick).removeMachine(kidOf(a, "Maskin B"), (d, t) -> {}));
		// alt er som før, også maskinlista
		assertEquals(words, a.drive(stick).keyWords());
		assertEquals("god fil", read(a, stick, "god"));
		assertEquals("god fil", read(b, stick, "god"));
		assertEquals(1, vaultDirs());
	}

	// ---------------------------------------------------------------- straumbrot

	interface Operation {
		void run(UsbDrive drive) throws Exception;
	}

	/** Bryt operasjonen etter kvart einaste delsteg, og kontrollerer at eininga alltid kan opnast etterpå. */
	private int cutEverywhere(Operation operation, Operation check) throws Exception {
		var stickBackup = temp.resolve("usb0");
		var aBackup = temp.resolve("a0");
		copyTree(stick, stickBackup);
		var bBackup = temp.resolve("b0");
		copyTree(a.home, aBackup);
		Files.createDirectories(b.home);
		copyTree(b.home, bBackup);
		for (int i = 0; ; i++) {
			copyTree(stickBackup, stick);
			copyTree(aBackup, a.home);
			copyTree(bBackup, b.home);
			try {
				operation.run(a.drive(stick, i));
				check.run(a.drive(stick));
				return i;
			} catch (PowerCut e) {
				check.run(a.drive(stick));
			}
		}
	}

	@Test
	void straumbrotUnderFjerning() throws Exception {
		a.drive(stick).create(recovery);
		b.drive(stick).enroll(words());
		write(a, stick, "fil", "innhald");
		var kidB = kidOf(a, "Maskin B");
		int steps = cutEverywhere(d -> d.removeMachine(kidB, (x, y) -> {}), d -> {
			assertEquals("innhald", read(a, stick, "fil"));
			assertEquals(1, vaultDirs(), "ingen halvferdige mapper skal liggja att etter opning");
			// enten er bytet ikkje byrja, eller så er det fullført
			boolean bInList = d.machines().stream().anyMatch(m -> m.kid().equals(kidB));
			if (!bInList) {
				assertCode(Code.NO_ACCESS, () -> open(b, stick));
			} else {
				assertEquals("innhald", read(b, stick, "fil"));
			}
		});
		assertTrue(steps > 20, "for få delsteg: " + steps);
	}

	@Test
	void straumbrotUnderKopiering() throws Exception {
		a.drive(stick).create(recovery);
		b.drive(stick).enroll(words());
		for (int i = 0; i < 5; i++) {
			write(a, stick, "fil" + i, "innhald" + i);
		}
		for (int cut = 1; cut <= 10; cut += 3) {
			int at = cut;
			var kidB = kidOf(a, "Maskin B");
			assertThrows(PowerCut.class, () -> a.drive(stick).removeMachine(kidB, (done, total) -> {
				if (done == at) {
					throw new PowerCut();
				}
			}));
			assertEquals(2, vaultDirs());
			for (int i = 0; i < 5; i++) {
				assertEquals("innhald" + i, read(a, stick, "fil" + i));
			}
			assertEquals(1, vaultDirs());
			assertCode(Code.NO_ACCESS, () -> open(b, stick));
			b.drive(stick).enroll(words());
		}
	}

	@Test
	void straumbrotUnderNyMaskin() throws Exception {
		b.drive(stick).create(recovery);
		write(b, stick, "fil", "innhald");
		Files.createDirectories(a.home);
		int steps = cutEverywhere(d -> d.enroll(words()), d -> {
			assertEquals("innhald", read(b, stick, "fil"));
			// A kan alltid prøva på nytt med orda
			d.enroll(words());
			assertEquals("innhald", read(a, stick, "fil"));
			assertEquals("innhald", read(b, stick, "fil"));
		});
		assertEquals(6, steps);
	}

	@Test
	void straumbrotUnderOppretting() throws Exception {
		Files.createDirectories(a.home);
		cutEverywhere(d -> d.create(recovery), d -> {
			if (!d.isTryggUsb()) {
				d.create(recovery);
			}
			open(a, stick).close();
		});
	}
}
