// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Det denne maskina hugsar om kvar eining: kva nøkkel ho brukar, og kor ny tilgangsfila var sist.
 * Ligg på intern disk, aldri på USB-eininga. Inneheld ingen hemmelege nøklar.
 */
final class LocalStore {

	private static final int MAX_SIZE = 64 * 1024;

	/** @param pendingKeyId nøkkelen denne maskina sjølv er i ferd med å byta til, elles null */
	record Entry(byte[] stickId, String kid, String keyRef, long gen, byte[] keyId, byte[] pendingKeyId) {

		/** Hugsar kva som sist var på eininga. Eit påbyrja nøkkelbyte er ferdig når nøkkelen er teken i bruk. */
		Entry seen(long newGen, byte[] newKeyId) {
			return new Entry(stickId, kid, keyRef, newGen, newKeyId, Arrays.equals(newKeyId, pendingKeyId) ? null : pendingKeyId);
		}

		Entry changingTo(byte[] nextKeyId) {
			return new Entry(stickId, kid, keyRef, gen, keyId, nextKeyId);
		}
	}

	private final Path dir;

	LocalStore(Path stateDirectory) {
		this.dir = stateDirectory.resolve("einingar");
	}

	private Path file(byte[] stickId) {
		return dir.resolve(HexFormat.of().formatHex(stickId) + ".json");
	}

	synchronized Optional<Entry> find(byte[] stickId) throws IOException {
		var file = file(stickId);
		return Files.isRegularFile(file) ? Optional.of(read(file)) : Optional.empty();
	}

	/** Finn oppføringa der {@code kid} står i lista frå tilgangsfila. */
	synchronized Optional<Entry> findByKid(List<String> kids) throws IOException {
		return all().stream().filter(e -> kids.contains(e.kid())).findFirst();
	}

	private List<Entry> all() throws IOException {
		if (!Files.isDirectory(dir)) {
			return List.of();
		}
		var out = new ArrayList<Entry>();
		try (var files = Files.newDirectoryStream(dir, "*.json")) {
			for (var file : files) {
				try {
					out.add(read(file));
				} catch (IOException e) {
					// éi øydelagd oppføring skal ikkje stoppa dei andre einingane
					System.getLogger(LocalStore.class.getName()).log(System.Logger.Level.WARNING, "Hoppar over uleseleg oppføring i hugselista");
				}
			}
		}
		return out;
	}

	private static Entry read(Path file) throws IOException {
		if (Files.size(file) > MAX_SIZE) {
			throw new IOException("Oppføringa er for stor");
		}
		var entry = Json.MAPPER.readValue(Files.readAllBytes(file), Entry.class);
		if (entry == null || entry.stickId() == null || entry.kid() == null || entry.keyRef() == null || entry.keyId() == null) {
			throw new IOException("Oppføringa er ufullstendig");
		}
		return entry;
	}

	synchronized void save(Entry entry) throws IOException {
		Files.createDirectories(dir);
		var posix = Files.getFileAttributeView(dir, PosixFileAttributeView.class);
		if (posix != null) {
			posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
		}
		var target = file(entry.stickId());
		var temp = target.resolveSibling(target.getFileName() + ".tmp");
		AccessStore.writeSynced(temp, Json.MAPPER.writeValueAsBytes(entry));
		AccessStore.moveInto(temp, target);
	}

	synchronized void remove(byte[] stickId) throws IOException {
		Files.deleteIfExists(file(stickId));
	}
}
