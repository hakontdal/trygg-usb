// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import com.fasterxml.jackson.annotation.JsonIgnore;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Det krypterte innhaldet i tilgangsfila. Sjå docs/nokkeldesign.md punkt 3.3. */
record AccessContent(int v, byte[] stickId, long gen, VaultRef current, VaultRef next, List<String> trash, List<Recipient> recipients) {

	static final int STICK_ID_LENGTH = 16;
	static final int MASTERKEY_LENGTH = 64;
	static final Pattern VAULT_DIR = Pattern.compile("vault-[0-9a-f]{16}");
	private static final long MAX_GEN = (1L << 53) - 1;
	private static final int MAX_NAME = 64;

	record VaultRef(String dir, byte[] masterkey, byte[] keyId) {

		static VaultRef create(String dir, byte[] masterkey) {
			return new VaultRef(dir, masterkey, computeKeyId(masterkey));
		}
	}

	record Recipient(String kid, String type, String name, String platform, String addedAt, Jwe.Jwk jwk) {

		static Recipient machine(String kid, String name, String platform, ECPublicKey key) {
			return new Recipient(kid, "machine", cleanName(name), platform, now(), Jwe.Jwk.of(key));
		}

		static Recipient recovery(String kid, ECPublicKey key) {
			return new Recipient(kid, "recovery", "Gjenoppretting", null, now(), Jwe.Jwk.of(key));
		}

		private static String now() {
			return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
		}

		@JsonIgnore
		boolean isRecovery() {
			return "recovery".equals(type);
		}
	}

	/** Innhaldet kunne lesast, men følgjer ikkje reglane. */
	static final class InvalidContentException extends Exception {
		InvalidContentException(String message) {
			super(message);
		}
	}

	static byte[] computeKeyId(byte[] masterkey) {
		try {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(masterkey, "HmacSHA256"));
			return mac.doFinal("TryggUSB keyId v1".getBytes(StandardCharsets.US_ASCII));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Seks ord som to maskiner kan samanlikna. */
	static List<String> keyWords(byte[] keyId) {
		return RecoveryWords.words(keyId, 6);
	}

	/** Gjer eit maskinnamn gyldig: utan styreteikn og høgst 64 teikn. */
	static String cleanName(String name) {
		var cleaned = new StringBuilder();
		if (name != null) {
			name.strip().codePoints().filter(cp -> !isForbidden(cp)).limit(MAX_NAME).forEach(cp -> {
				if (cleaned.length() + Character.charCount(cp) <= MAX_NAME) {
					cleaned.appendCodePoint(cp);
				}
			});
		}
		return cleaned.isEmpty() ? "Utan namn" : cleaned.toString();
	}

	/** Styreteikn og usynlege teikn som kan snu eller skjula tekst i maskinlista. */
	private static boolean isForbidden(int cp) {
		return switch (Character.getType(cp)) {
			case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
			default -> false;
		};
	}

	byte[] toJson() throws IOException {
		return Json.MAPPER.writeValueAsBytes(this);
	}

	static AccessContent fromJson(byte[] json) throws InvalidContentException {
		AccessContent content;
		try {
			content = Json.MAPPER.readValue(json, AccessContent.class);
		} catch (IOException e) {
			// årsaka kan innehalda utdrag av innhaldet, så ho blir ikkje teken med
			throw new InvalidContentException("Innhaldet i tilgangsfila har ugyldig form");
		}
		require(content != null, "tomt");
		try {
			content.validate();
		} catch (InvalidContentException e) {
			content.destroy();
			throw e;
		}
		return content;
	}

	/** Kontrollerer alt i punkt 6, steg 3, utanom samsvaret med headeren. */
	void validate() throws InvalidContentException {
		require(v == 1, "v");
		require(stickId != null && stickId.length == STICK_ID_LENGTH, "stickId");
		require(gen >= 1 && gen <= MAX_GEN, "gen");
		require(current != null, "current");
		validateVault(current);
		var dirs = new HashSet<String>();
		dirs.add(current.dir());
		if (next != null) {
			validateVault(next);
			require(dirs.add(next.dir()), "next.dir");
			require(!MessageDigest.isEqual(current.keyId(), next.keyId()), "next.keyId");
		}
		require(trash != null && trash.size() <= 64, "trash");
		for (var dir : trash) {
			require(dir != null && VAULT_DIR.matcher(dir).matches() && dirs.add(dir), "trash");
		}
		require(recipients != null && !recipients.isEmpty() && recipients.size() <= Jwe.MAX_RECIPIENTS, "recipients");
		var kids = new HashSet<String>();
		int recovery = 0;
		for (var r : recipients) {
			require(r != null && r.kid() != null && Jwe.KID.matcher(r.kid()).matches() && kids.add(r.kid()), "kid");
			require("machine".equals(r.type()) || r.isRecovery(), "type");
			require(r.kid().startsWith(r.isRecovery() ? "r." : "m."), "kid og type");
			require(r.name() != null && !r.name().isBlank() && r.name().length() <= MAX_NAME && r.name().codePoints().noneMatch(AccessContent::isForbidden), "name");
			require(r.platform() == null || r.platform().matches("[a-z0-9]{1,16}"), "platform");
			require(r.jwk() != null, "jwk");
			try {
				Instant.parse(r.addedAt());
				r.jwk().toKey();
			} catch (DateTimeException | NullPointerException | InvalidKeyException e) {
				throw new InvalidContentException("Ugyldig felt i tilgangsfila: mottakar");
			}
			recovery += r.isRecovery() ? 1 : 0;
		}
		require(recovery == 1, "gjenoppretting");
	}

	private static void validateVault(VaultRef ref) throws InvalidContentException {
		require(ref.dir() != null && VAULT_DIR.matcher(ref.dir()).matches(), "dir");
		require(ref.masterkey() != null && ref.masterkey().length == MASTERKEY_LENGTH, "masterkey");
		require(ref.keyId() != null && MessageDigest.isEqual(ref.keyId(), computeKeyId(ref.masterkey())), "keyId");
	}

	private static void require(boolean ok, String what) throws InvalidContentException {
		if (!ok) {
			throw new InvalidContentException("Ugyldig felt i tilgangsfila: " + what);
		}
	}

	AccessContent with(VaultRef newCurrent, VaultRef newNext, List<String> newTrash, List<Recipient> newRecipients) {
		return new AccessContent(v, stickId, gen + 1, newCurrent, newNext, List.copyOf(newTrash), List.copyOf(newRecipients));
	}

	AccessContent withRecipient(Recipient added, String replacedKid) {
		var list = new ArrayList<>(recipients);
		list.removeIf(r -> r.kid().equals(replacedKid));
		list.add(added);
		return with(current, next, trash, list);
	}

	List<Jwe.Recipient> jweRecipients() throws InvalidKeyException {
		var out = new ArrayList<Jwe.Recipient>();
		for (var r : recipients) {
			out.add(new Jwe.Recipient(r.kid(), r.jwk().toKey()));
		}
		return out;
	}

	List<MachineInfo> machineInfos(String ownKid) {
		return recipients.stream() //
				.map(r -> new MachineInfo(r.kid(), r.isRecovery(), r.name(), r.platform(), Instant.parse(r.addedAt()), r.kid().equals(ownKid))) //
				.toList();
	}

	/** Overskriv hovudnøklane. Objektet kan ikkje brukast etterpå. */
	void destroy() {
		if (current != null && current.masterkey() != null) {
			Arrays.fill(current.masterkey(), (byte) 0);
		}
		if (next != null && next.masterkey() != null) {
			Arrays.fill(next.masterkey(), (byte) 0);
		}
	}

	/** Records skriv ut alle felt. Det vil vi aldri her. */
	@Override
	public String toString() {
		return "AccessContent[gen=" + gen + "]";
	}
}
