// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.AccessContent.Recipient;
import no.tryggusb.core.AccessContent.VaultRef;
import no.tryggusb.core.TryggUsbException.Code;
import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.core.platform.MachineKeySelfTest;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reglane for éi TryggUSB-eining: opna, oppretta, leggja til og fjerna maskiner.
 * Klassen er ikkje trådsikker. {@link TryggUsb} sørgjer for éin operasjon om gongen.
 * Punkttilvisingane gjeld docs/nokkeldesign.md.
 */
final class UsbDrive {

	static final String FOLDER = "TryggUSB";
	private static final System.Logger LOG = System.getLogger(UsbDrive.class.getName());
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String NO_ACCESS = "Denne maskina kan ikkje opna USB-eininga.";

	private final Path folder;
	private final AccessStore store;
	private final LocalStore local;
	private final MachineKeyProvider keys;
	private final String machineName;
	private final String platform;
	private final Runnable step;

	UsbDrive(Path root, LocalStore local, MachineKeyProvider keys, String machineName, String platform) {
		this(root, local, keys, machineName, platform, () -> {});
	}

	/** @param step blir kalla mellom delstega som endrar eininga. Testane brukar det til å simulera straumbrot */
	UsbDrive(Path root, LocalStore local, MachineKeyProvider keys, String machineName, String platform, Runnable step) {
		this.folder = root.resolve(FOLDER);
		this.step = step;
		this.store = new AccessStore(folder, step);
		this.local = local;
		this.keys = keys;
		this.machineName = machineName;
		this.platform = platform;
	}

	/** Ei open eining. {@code root} er rota i det dekrypterte filsystemet. */
	record Session(FileSystem fileSystem, byte[] stickId, boolean readOnly) implements AutoCloseable {

		Path root() {
			return fileSystem.getPath("/");
		}

		@Override
		public void close() throws IOException {
			fileSystem.close();
		}
	}

	/** Tilgangsfila etter at alle kontrollane i punkt 6 er gjorde. */
	private record Loaded(AccessContent content, LocalStore.Entry entry, boolean older) implements AutoCloseable {
		@Override
		public void close() {
			content.destroy();
		}
	}

	private record Decrypted(AccessContent content, String kid, byte[] raw) {
	}

	boolean isTryggUsb() {
		return Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) && store.exists();
	}

	/** Har denne maskina ein nøkkel til eininga? Opnar ingenting. */
	boolean isKnownHere() throws TryggUsbException {
		try {
			for (var slot : List.of(store.readMain(), store.readBackup())) {
				if (slot.jwe() != null && local.findByKid(slot.jwe().kids()).isPresent()) {
					return true;
				}
			}
			return false;
		} catch (IOException e) {
			throw io(e);
		}
	}

	// ---------------------------------------------------------------- opning

	Session open(boolean acceptOlder, boolean acceptKeyChange, VaultFiles.Progress progress) throws TryggUsbException {
		try (var loaded = load(acceptOlder, acceptKeyChange)) {
			boolean readOnly = loaded.older() || Files.getFileStore(folder).isReadOnly();
			var content = loaded.content();
			if (!readOnly) {
				content = finishPending(loaded, progress);
			}
			try {
				var fs = VaultFiles.open(folder.resolve(content.current().dir()), content.current().masterkey(), readOnly);
				return new Session(fs, content.stickId(), readOnly);
			} finally {
				content.destroy();
			}
		} catch (IOException e) {
			throw io(e);
		}
	}

	List<MachineInfo> machines() throws TryggUsbException {
		try (var loaded = load(true, false)) {
			return loaded.content().machineInfos(loaded.entry().kid());
		}
	}

	List<String> keyWords() throws TryggUsbException {
		try (var loaded = load(true, false)) {
			return AccessContent.keyWords(loaded.content().current().keyId());
		}
	}

	/** Punkt 6: les, opna, kontroller og samanlikn med den lokale hugselista. */
	private Loaded load(boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException {
		requireTryggUsb();
		try {
			var main = store.readMain();
			var backup = store.readBackup();
			if (main.jwe() == null && backup.jwe() == null) {
				throw new TryggUsbException(Code.DAMAGED, "Begge tilgangsfilene på USB-eininga er øydelagde. Bruk reservekopien din.");
			}
			var allKids = new ArrayList<String>();
			for (var slot : List.of(main, backup)) {
				if (slot.jwe() != null) {
					allKids.addAll(slot.jwe().kids());
				}
			}
			var entry = local.findByKid(allKids).orElseThrow(() -> new TryggUsbException(Code.NO_ACCESS, NO_ACCESS));
			Decrypted chosen;
			try (var key = keys.load(entry.keyRef())) {
				chosen = choose(main, backup, Set.of(entry.kid()), key::deriveSha256);
			} catch (MachineKeyException e) {
				throw new TryggUsbException(Code.KEY_UNAVAILABLE, "Tryggleiksbrikka svarar ikkje, eller maskinnøkkelen er borte. Bruk gjenopprettingsorda dersom dette held fram.", e);
			}
			if (chosen == null) {
				throw new TryggUsbException(Code.NO_ACCESS, NO_ACCESS);
			}
			var content = chosen.content();
			try {
				boolean older = compareWithLocal(content, entry, acceptOlder, acceptKeyChange);
				if (!older) {
					heal(main, backup, chosen.raw());
					entry = entry.seen(content.gen(), content.current().keyId().clone());
					local.save(entry);
				}
				return new Loaded(content, entry, older);
			} catch (TryggUsbException | IOException | RuntimeException e) {
				content.destroy();
				throw e;
			}
		} catch (IOException e) {
			throw io(e);
		}
	}

	/** Tabellen i punkt 6, steg 4. Returnerer sann når fila er eldre og brukaren har godteke det. */
	private boolean compareWithLocal(AccessContent content, LocalStore.Entry entry, boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException {
		if (!Arrays.equals(content.stickId(), entry.stickId())) {
			throw new TryggUsbException(Code.DAMAGED, "Tilgangsfila høyrer til ei anna USB-eining.");
		}
		if (content.gen() < entry.gen()) {
			if (!acceptOlder) {
				throw new TryggUsbException(Code.OLDER, "Tilgangsfila er eldre enn sist. Nokon kan ha lagt tilbake ein gammal kopi. USB-eininga kan opnast berre for lesing. Er du trygg på at USB-eininga er rett, kan du godkjenna maskina på nytt med gjenopprettingsorda.");
			}
			return true;
		}
		if (!MessageDigest.isEqual(content.current().keyId(), entry.keyId())) {
			if (content.gen() == entry.gen()) {
				throw new TryggUsbException(Code.DAMAGED, "Tilgangsfila er endra på ein måte som ikkje skal kunna skje. USB-eininga blir ikkje opna.");
			}
			// eit byte denne maskina sjølv heldt på med då straumen gjekk, treng ikkje spørsmål
			boolean ownChange = entry.pendingKeyId() != null && MessageDigest.isEqual(content.current().keyId(), entry.pendingKeyId());
			if (!acceptKeyChange && !ownChange) {
				var change = new TryggUsbException.KeyChange(content.machineInfos(entry.kid()), AccessContent.keyWords(content.current().keyId()));
				throw new TryggUsbException(Code.KEY_CHANGED, "Hovudnøkkelen på denne USB-eininga er bytt. Har du fjerna ei maskin eller laga ny gjenopprettingsnøkkel?", null, change);
			}
		}
		return false;
	}

	/**
	 * Opnar begge filene og vel den nyaste. Null når ingen av dei let seg opna med denne nøkkelen.
	 * <p>
	 * .bak blir alltid skriven først. Er .bak gyldig utan å ha vår mottakar, medan hovudfila har han,
	 * er vi difor fjerna, og den gamle hovudfila skal ikkje brukast.
	 */
	private Decrypted choose(AccessStore.Slot main, AccessStore.Slot backup, Set<String> kids, KeyDeriver key) throws MachineKeyException, TryggUsbException {
		var fromMain = decrypt(main, kids, key);
		var fromBackup = decrypt(backup, kids, key);
		boolean removed = backup.jwe() != null && backup.jwe().kids().stream().noneMatch(kids::contains);
		if (removed) {
			if (fromMain != null) {
				fromMain.content().destroy();
			}
			return null;
		}
		if (fromMain == null || fromBackup == null) {
			return fromMain != null ? fromMain : fromBackup;
		}
		var newest = fromBackup.content().gen() > fromMain.content().gen() ? fromBackup : fromMain;
		(newest == fromMain ? fromBackup : fromMain).content().destroy();
		return newest;
	}

	/**
	 * Vel den nyaste fila som orda opnar. Her gjeld ikkje regelen om at .bak avgjer åleine:
	 * ei forfalska .bak skulle elles kunna stengja brukaren ute for godt. Skrivinga etterpå reparerer henne.
	 */
	private Decrypted chooseForRecovery(AccessStore.Slot main, AccessStore.Slot backup, RecoveryKey recovery) throws MachineKeyException, TryggUsbException {
		Decrypted newest = null;
		TryggUsbException problem = null;
		for (var slot : List.of(main, backup)) {
			if (slot.jwe() == null) {
				continue;
			}
			var kids = Set.copyOf(slot.jwe().kids().stream().filter(k -> k.startsWith("r.")).toList());
			try {
				var candidate = decrypt(slot, kids, recovery);
				if (candidate == null) {
					continue;
				}
				if (newest == null || candidate.content().gen() > newest.content().gen()) {
					if (newest != null) {
						newest.content().destroy();
					}
					newest = candidate;
				} else {
					candidate.content().destroy();
				}
			} catch (TryggUsbException e) {
				problem = e;
			}
		}
		if (newest == null && problem != null) {
			throw problem;
		}
		return newest;
	}

	private Decrypted decrypt(AccessStore.Slot slot, Set<String> kids, KeyDeriver key) throws MachineKeyException, TryggUsbException {
		if (slot.jwe() == null) {
			return null;
		}
		for (var kid : slot.jwe().kids()) {
			if (!kids.contains(kid)) {
				continue;
			}
			byte[] json;
			try {
				json = slot.jwe().decrypt(kid, key);
			} catch (Jwe.JweException e) {
				continue;
			}
			try {
				var content = AccessContent.fromJson(json);
				if (!content.recipients().stream().map(Recipient::kid).toList().equals(slot.jwe().kids())) {
					content.destroy();
					throw new TryggUsbException(Code.DAMAGED, "Maskinlista i tilgangsfila er endra. USB-eininga blir ikkje opna.");
				}
				return new Decrypted(content, kid, slot.data());
			} catch (AccessContent.InvalidContentException e) {
				throw new TryggUsbException(Code.DAMAGED, "Tilgangsfila har ugyldig innhald. USB-eininga blir ikkje opna.", e);
			} finally {
				Arrays.fill(json, (byte) 0);
			}
		}
		return null;
	}

	/** Punkt 6, steg 7: gjer dei to filene like att. Ei skriveverna eining skal likevel kunna opnast. */
	private void heal(AccessStore.Slot main, AccessStore.Slot backup, byte[] newest) {
		try {
			if (!Arrays.equals(main.data(), newest)) {
				store.writeMain(newest);
			}
			if (!Arrays.equals(backup.data(), newest)) {
				store.writeBackup(newest);
			}
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å reparera den andre tilgangsfila");
		}
	}

	private LocalStore.Entry save(AccessContent content, LocalStore.Entry entry) throws IOException, TryggUsbException {
		writeAccess(content);
		var updated = entry.seen(content.gen(), content.current().keyId().clone());
		local.save(updated);
		return updated;
	}

	private void writeAccess(AccessContent content) throws IOException, TryggUsbException {
		byte[] json = null;
		try {
			content.validate();
			json = content.toJson();
			store.writeBoth(Jwe.encrypt(json, content.jweRecipients(), RANDOM));
		} catch (AccessContent.InvalidContentException | GeneralSecurityException e) {
			throw new TryggUsbException(Code.DAMAGED, "Klarte ikkje å laga ei gyldig tilgangsfil.", e);
		} finally {
			if (json != null) {
				Arrays.fill(json, (byte) 0);
			}
		}
	}

	// ---------------------------------------------------------------- oppretting

	/** Kontrollar som skal feila før brukaren skriv av 24 ord. */
	void checkCanCreate() throws TryggUsbException {
		requireKeys();
		if (isTryggUsb()) {
			throw new TryggUsbException(Code.ALREADY_TRYGGUSB, "USB-eininga har TryggUSB frå før.");
		}
		if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
			throw new TryggUsbException(Code.ALREADY_TRYGGUSB, "USB-eininga har alt ei mappe som heiter TryggUSB, men ho manglar tilgangsfil. Flytt eller slett mappa først.");
		}
		var root = folder.getParent();
		if (!Files.isDirectory(root) || !Files.isWritable(root)) {
			throw new TryggUsbException(Code.IO, "USB-eininga er skriveverna eller kan ikkje lesast.");
		}
	}

	/** Punkt 8.1, steg 3. Ryddar opp etter seg dersom noko feilar. */
	void create(RecoveryKey recovery) throws TryggUsbException {
		checkCanCreate();
		var stickId = random(AccessContent.STICK_ID_LENGTH);
		var masterkey = random(AccessContent.MASTERKEY_LENGTH);
		var kid = randomKid('m');
		var vault = VaultRef.create(newVaultDir(), masterkey);
		String keyRef = null;
		boolean done = false;
		try (var key = createMachineKey(kid)) {
			keyRef = key.keyRef();
			var recipients = List.of( //
					Recipient.machine(kid, machineName, platform, P256.validated(key.publicKey())), //
					Recipient.recovery(randomKid('r'), recovery.publicKey()));
			var content = new AccessContent(1, stickId, 1, vault, null, List.of(), recipients);
			// hugselista først: utan henne ville maskina ikkje kjenna att si eiga eining
			local.save(new LocalStore.Entry(stickId, kid, keyRef, 1, vault.keyId(), null));
			Files.createDirectory(folder);
			VaultFiles.create(folder.resolve(vault.dir()), masterkey);
			writeAccess(content);
			done = true;
		} catch (IOException e) {
			throw io(e);
		} catch (InvalidKeyException e) {
			throw new TryggUsbException(Code.KEY_UNAVAILABLE, "Tryggleiksbrikka gav ein ugyldig nøkkel.", e);
		} finally {
			Arrays.fill(masterkey, (byte) 0);
			if (!done && keyRef != null) {
				undoCreate(stickId, keyRef, vault.dir());
			}
		}
	}

	private void undoCreate(byte[] stickId, String keyRef, String vaultDir) {
		deleteKeyQuietly(keyRef);
		try {
			local.remove(stickId);
			if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
				for (var name : List.of(AccessStore.MAIN, AccessStore.BACKUP, AccessStore.MAIN + ".tmp", AccessStore.BACKUP + ".tmp")) {
					Files.deleteIfExists(folder.resolve(name));
				}
				VaultFiles.delete(folder.resolve(vaultDir));
				Files.deleteIfExists(folder);
			}
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å rydda opp etter avbroten oppretting");
		}
	}

	// ---------------------------------------------------------------- ny maskin

	/** Punkt 8.2: legg til denne maskina med dei 24 orda. */
	List<MachineInfo> enroll(String words) throws TryggUsbException {
		requireTryggUsb();
		requireKeys();
		try (var recovery = RecoveryKey.fromWords(words)) {
			var main = store.readMain();
			var backup = store.readBackup();
			if (main.jwe() == null && backup.jwe() == null) {
				throw new TryggUsbException(Code.DAMAGED, "Begge tilgangsfilene på USB-eininga er øydelagde. Bruk reservekopien din.");
			}
			var chosen = chooseForRecovery(main, backup, recovery);
			if (chosen == null) {
				throw new TryggUsbException(Code.WRONG_WORDS, "Orda er rett skrivne, men høyrer ikkje til denne USB-eininga.");
			}
			try {
				return enroll(chosen.content());
			} finally {
				chosen.content().destroy();
			}
		} catch (IOException e) {
			throw io(e);
		} catch (MachineKeyException e) {
			throw new TryggUsbException(Code.WRONG_WORDS, "Klarte ikkje å bruka gjenopprettingsorda.", e);
		}
	}

	private List<MachineInfo> enroll(AccessContent content) throws TryggUsbException, IOException {
		var old = local.find(content.stickId()).orElse(null);
		if (content.recipients().size() >= Jwe.MAX_RECIPIENTS && (old == null || content.recipients().stream().noneMatch(r -> r.kid().equals(old.kid())))) {
			throw new TryggUsbException(Code.BAD_REQUEST, "USB-eininga har alt så mange maskiner som ho kan ha. Fjern ei først.");
		}
		var kid = randomKid('m');
		String keyRef = null;
		boolean done = false;
		try (var key = createMachineKey(kid)) {
			keyRef = key.keyRef();
			// same maskin med tapt eller gammal nøkkel blir bytt ut, ikkje lagd til to gonger
			var added = content.withRecipient(Recipient.machine(kid, machineName, platform, P256.validated(key.publicKey())), old == null ? null : old.kid());
			save(added, new LocalStore.Entry(content.stickId().clone(), kid, keyRef, 0, new byte[0], null));
			done = true;
			return added.machineInfos(kid);
		} catch (InvalidKeyException e) {
			throw new TryggUsbException(Code.KEY_UNAVAILABLE, "Tryggleiksbrikka gav ein ugyldig nøkkel.", e);
		} finally {
			if (done && old != null) {
				deleteKeyQuietly(old.keyRef());
			} else if (!done && keyRef != null && !kidIsOnDrive(kid)) {
				deleteKeyQuietly(keyRef);
			}
		}
	}

	private boolean kidIsOnDrive(String kid) {
		try {
			for (var slot : List.of(store.readMain(), store.readBackup())) {
				if (slot.jwe() != null && slot.jwe().kids().contains(kid)) {
					return true;
				}
			}
		} catch (IOException e) {
			// eininga er borte, så vi veit ikkje. Ein nøkkel for mykje er ufarleg
			return true;
		}
		return false;
	}

	// ---------------------------------------------------------------- nøkkelbyte

	/** Punkt 9: fjern ei maskin og krypter alt på nytt. */
	void removeMachine(String kid, VaultFiles.Progress progress) throws TryggUsbException {
		try (var loaded = load(false, false)) {
			var content = finishPending(loaded, progress);
			try {
				if (kid.equals(loaded.entry().kid())) {
					throw new TryggUsbException(Code.BAD_REQUEST, "Du kan ikkje fjerna maskina du sit ved. Gjer det frå ei anna godkjend maskin.");
				}
				var target = content.recipients().stream().filter(r -> r.kid().equals(kid)).findFirst() //
						.orElseThrow(() -> new TryggUsbException(Code.BAD_REQUEST, "Fann ikkje maskina i lista."));
				if (target.isRecovery()) {
					throw new TryggUsbException(Code.BAD_REQUEST, "Gjenopprettingsnøkkelen kan bytast, men ikkje fjernast.");
				}
				rotate(content, content.recipients().stream().filter(r -> !r.kid().equals(kid)).toList(), progress);
			} finally {
				content.destroy();
			}
		} catch (IOException e) {
			throw io(e);
		}
	}

	/** Punkt 10: byt gjenopprettingsnøkkel. Dei gamle orda sluttar å verka. */
	void replaceRecovery(RecoveryKey recovery, VaultFiles.Progress progress) throws TryggUsbException {
		try (var loaded = load(false, false)) {
			var content = finishPending(loaded, progress);
			try {
				var recipients = new ArrayList<>(content.recipients().stream().filter(r -> !r.isRecovery()).toList());
				recipients.add(Recipient.recovery(randomKid('r'), recovery.publicKey()));
				rotate(content, recipients, progress);
			} finally {
				content.destroy();
			}
		} catch (IOException e) {
			throw io(e);
		}
	}

	private LocalStore.Entry localEntry(AccessContent content) throws IOException {
		return local.find(content.stickId()).orElseThrow(() -> new IOException("Hugselista manglar USB-eininga"));
	}

	private void rotate(AccessContent content, List<Recipient> recipients, VaultFiles.Progress progress) throws IOException, TryggUsbException {
		requireSpace(content);
		var masterkey = random(AccessContent.MASTERKEY_LENGTH);
		var started = content.with(content.current(), VaultRef.create(newVaultDir(), masterkey), content.trash(), recipients);
		try {
			save(started, localEntry(content));
			try {
				finishRotation(started, progress);
			} catch (TryggUsbException e) {
				// den gamle kvelven er urørt. Gå tilbake til utgangspunktet, med den opphavlege maskinlista
				abortRotation(started, content.recipients());
				throw e;
			}
		} finally {
			Arrays.fill(masterkey, (byte) 0);
		}
	}

	/** Punkt 9.1, steg 4–7. Byrjar på nytt med ei tom ny mappe, også etter eit avbrot. */
	private AccessContent finishRotation(AccessContent started, VaultFiles.Progress progress) throws IOException, TryggUsbException {
		var from = started.current();
		var to = started.next();
		step.run();
		VaultFiles.delete(folder.resolve(to.dir()));
		step.run();
		requireSpace(started);
		VaultFiles.create(folder.resolve(to.dir()), to.masterkey());
		step.run();
		VaultFiles.copyAndVerify(folder.resolve(from.dir()), from.masterkey(), folder.resolve(to.dir()), to.masterkey(), progress);
		var trash = new ArrayList<>(started.trash());
		trash.add(from.dir());
		local.save(localEntry(started).changingTo(to.keyId().clone()));
		var switched = started.with(to, null, trash, started.recipients());
		save(switched, localEntry(started));
		return emptyTrash(switched);
	}

	private AccessContent abortRotation(AccessContent started, List<Recipient> recipients) throws IOException, TryggUsbException {
		var trash = new ArrayList<>(started.trash());
		trash.add(started.next().dir());
		var aborted = started.with(started.current(), null, trash, recipients);
		save(aborted, localEntry(started));
		return emptyTrash(aborted);
	}

	/** Slettar mappene i trash. Feilar det, prøver vi att ved neste opning. */
	private AccessContent emptyTrash(AccessContent content) throws IOException, TryggUsbException {
		if (content.trash().isEmpty()) {
			return content;
		}
		try {
			for (var dir : content.trash()) {
				step.run();
				VaultFiles.delete(folder.resolve(dir));
			}
		} catch (IOException e) {
			LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å sletta ei gammal kvelvmappe no. Prøver att ved neste opning");
			return content;
		}
		var cleaned = content.with(content.current(), null, List.of(), content.recipients());
		save(cleaned, localEntry(content));
		return cleaned;
	}

	/** Punkt 9.2: fullfør eit nøkkelbyte som vart avbrote. */
	private AccessContent finishPending(Loaded loaded, VaultFiles.Progress progress) throws IOException, TryggUsbException {
		var content = loaded.content();
		if (content.next() != null) {
			try {
				return finishRotation(content, progress);
			} catch (TryggUsbException e) {
				if (e.code() != Code.DAMAGED && e.code() != Code.NO_SPACE) {
					throw e;
				}
				// brukaren skal framleis nå filene sine, sjølv om bytet ikkje kan fullførast
				LOG.log(System.Logger.Level.WARNING, "Det avbrotne nøkkelbytet kunne ikkje fullførast: " + e.code());
				return abortRotation(content, content.recipients());
			}
		}
		return emptyTrash(content);
	}

	private void requireSpace(AccessContent content) throws IOException, TryggUsbException {
		long size = VaultFiles.sizeOnDisk(folder.resolve(content.current().dir()));
		long needed = size + size / 20 + 64L * 1024 * 1024;
		long free = Files.getFileStore(folder).getUsableSpace();
		if (free < needed) {
			throw new TryggUsbException(Code.NO_SPACE, String.format(Locale.ROOT, //
					"USB-eininga har for lite ledig plass. Alt må krypterast på nytt, og det krev %d MB ledig. Det er %d MB no.", (needed >> 20) + 1, free >> 20));
		}
	}

	// ---------------------------------------------------------------- hjelp

	private MachineKey createMachineKey(String kid) throws TryggUsbException {
		MachineKey key = null;
		try {
			key = keys.create(kid);
			MachineKeySelfTest.run(key);
			return key;
		} catch (MachineKeyException e) {
			if (key != null) {
				key.close();
				deleteKeyQuietly(key.keyRef());
			}
			throw new TryggUsbException(Code.KEY_UNAVAILABLE, "Tryggleiksbrikka klarte ikkje å laga ein nøkkel.", e);
		}
	}

	private void deleteKeyQuietly(String keyRef) {
		try {
			keys.delete(keyRef);
		} catch (MachineKeyException e) {
			LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å sletta ein ubrukt maskinnøkkel");
		}
	}

	private void requireKeys() throws TryggUsbException {
		if (!keys.isAvailable()) {
			throw new TryggUsbException(Code.KEY_UNAVAILABLE, keys.unavailableReason());
		}
	}

	private void requireTryggUsb() throws TryggUsbException {
		if (!isTryggUsb()) {
			throw new TryggUsbException(Code.NOT_TRYGGUSB, "Dette er ikkje ei USB-eining med TryggUSB.");
		}
	}

	private static byte[] random(int length) {
		var out = new byte[length];
		RANDOM.nextBytes(out);
		return out;
	}

	private static String randomKid(char type) {
		return type + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(random(16));
	}

	private static String newVaultDir() {
		return "vault-" + HexFormat.of().formatHex(random(8));
	}

	static TryggUsbException io(IOException e) {
		return new TryggUsbException(Code.IO, "Klarte ikkje å lesa frå eller skriva til USB-eininga. Sjekk at ho sit godt i.", e);
	}
}
