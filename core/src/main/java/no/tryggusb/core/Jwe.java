// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import com.fasterxml.jackson.annotation.JsonProperty;
import no.tryggusb.core.platform.MachineKeyException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * JWE (RFC 7516), General JSON Serialization, med éi fast samansetjing:
 * ECDH-ES+A256KW på P-256 for kvar mottakar og A256GCM for innhaldet.
 * Alt anna blir avvist. Formatet står i docs/nokkeldesign.md punkt 3 og 4.
 */
final class Jwe {

	static final int MAX_FILE_SIZE = 256 * 1024;
	static final int MAX_RECIPIENTS = 64;
	static final Pattern KID = Pattern.compile("[mr]\\.[A-Za-z0-9_-]{22}");

	private static final String ALG = "ECDH-ES+A256KW";
	private static final int GCM_TAG_LENGTH = 16;
	private static final int GCM_IV_LENGTH = 12;
	private static final byte[] PROTECTED_JSON = "{\"enc\":\"A256GCM\",\"cty\":\"json\",\"crit\":[\"tryggusb.v\"],\"tryggusb.v\":1}".getBytes(StandardCharsets.US_ASCII);

	/** Concat KDF, runde 1. */
	static final byte[] KDF_PREPEND = {0, 0, 0, 1};
	/** OtherInfo: algoritmenamn, tom apu, tom apv og 256 bit. */
	static final byte[] KDF_APPEND = ByteBuffer.allocate(4 + ALG.length() + 4 + 4 + 4) //
			.putInt(ALG.length()).put(ALG.getBytes(StandardCharsets.US_ASCII)).putInt(0).putInt(0).putInt(256).array();

	record Recipient(String kid, ECPublicKey publicKey) {
	}

	record Jwk(String kty, String crv, byte[] x, byte[] y) {

		static Jwk of(ECPublicKey key) {
			return new Jwk("EC", "P-256", P256.x(key), P256.y(key));
		}

		ECPublicKey toKey() throws InvalidKeyException {
			if (!"EC".equals(kty) || !"P-256".equals(crv)) {
				throw new InvalidKeyException("Ukjend nøkkeltype");
			}
			return P256.publicKey(x, y);
		}
	}

	private record Header(String alg, String kid, Jwk epk) {
	}

	private record Entry(Header header, @JsonProperty("encrypted_key") byte[] encryptedKey) {
	}

	private record File(@JsonProperty("protected") String protectedHeader, List<Entry> recipients, byte[] iv, byte[] ciphertext, byte[] tag) {
	}

	private record ProtectedHeader(String enc, String cty, List<String> crit, @JsonProperty("tryggusb.v") int version) {
	}

	/** Fila er øydelagd, endra eller laga for ein annan nøkkel. */
	static final class JweException extends Exception {
		JweException(String message) {
			super(message);
		}

		JweException(String message, Throwable cause) {
			super(message, cause);
		}
	}

	private final File file;

	private Jwe(File file) {
		this.file = file;
	}

	static byte[] encrypt(byte[] plaintext, List<Recipient> recipients, SecureRandom random) throws GeneralSecurityException, IOException {
		if (recipients.isEmpty() || recipients.size() > MAX_RECIPIENTS) {
			throw new IllegalArgumentException("Ugyldig tal på mottakarar");
		}
		var cek = new byte[32];
		var iv = new byte[GCM_IV_LENGTH];
		random.nextBytes(cek);
		random.nextBytes(iv);
		try {
			var entries = new ArrayList<Entry>();
			for (var recipient : recipients) {
				var ephemeral = P256.generate();
				var kek = SoftwareEcdh.deriveSha256((ECPrivateKey) ephemeral.getPrivate(), P256.validated(recipient.publicKey()), KDF_PREPEND, KDF_APPEND);
				try {
					var cipher = Cipher.getInstance("AESWrap");
					cipher.init(Cipher.WRAP_MODE, new SecretKeySpec(kek, "AES"));
					var wrapped = cipher.wrap(new SecretKeySpec(cek, "AES"));
					entries.add(new Entry(new Header(ALG, recipient.kid(), Jwk.of((ECPublicKey) ephemeral.getPublic())), wrapped));
				} finally {
					Arrays.fill(kek, (byte) 0);
				}
			}
			var protectedHeader = Base64.getUrlEncoder().withoutPadding().encodeToString(PROTECTED_JSON);
			var cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(8 * GCM_TAG_LENGTH, iv));
			cipher.updateAAD(protectedHeader.getBytes(StandardCharsets.US_ASCII));
			var sealed = cipher.doFinal(plaintext);
			var split = sealed.length - GCM_TAG_LENGTH;
			var out = Json.MAPPER.writeValueAsBytes(new File(protectedHeader, entries, iv, Arrays.copyOf(sealed, split), Arrays.copyOfRange(sealed, split, sealed.length)));
			if (out.length > MAX_FILE_SIZE) {
				throw new IOException("Tilgangsfila vart for stor");
			}
			return out;
		} finally {
			Arrays.fill(cek, (byte) 0);
		}
	}

	static Jwe parse(byte[] data) throws JweException {
		if (data.length > MAX_FILE_SIZE) {
			throw new JweException("Tilgangsfila er for stor");
		}
		try {
			var file = Json.MAPPER.readValue(data, File.class);
			require(file != null && file.protectedHeader() != null && file.recipients() != null && file.ciphertext() != null, "felt manglar");
			require(file.iv() != null && file.iv().length == GCM_IV_LENGTH, "iv");
			require(file.tag() != null && file.tag().length == GCM_TAG_LENGTH, "tag");

			var header = Json.MAPPER.readValue(Base64.getUrlDecoder().decode(file.protectedHeader()), ProtectedHeader.class);
			require(header != null && "A256GCM".equals(header.enc()) && "json".equals(header.cty()) //
					&& List.of("tryggusb.v").equals(header.crit()) && header.version() == 1, "verna header");

			require(!file.recipients().isEmpty() && file.recipients().size() <= MAX_RECIPIENTS, "tal på mottakarar");
			var kids = new HashSet<String>();
			for (var entry : file.recipients()) {
				require(entry != null && entry.header() != null && entry.header().epk() != null, "mottakar");
				require(ALG.equals(entry.header().alg()), "alg");
				require(entry.header().kid() != null && KID.matcher(entry.header().kid()).matches() && kids.add(entry.header().kid()), "kid");
				require(entry.encryptedKey() != null && entry.encryptedKey().length == 40, "encrypted_key");
				entry.header().epk().toKey();
			}
			return new Jwe(file);
		} catch (IOException | IllegalArgumentException | InvalidKeyException e) {
			// årsaka kan innehalda utdrag av fila, så ho blir ikkje teken med
			throw new JweException("Tilgangsfila har ugyldig form");
		}
	}

	private static void require(boolean ok, String what) throws JweException {
		if (!ok) {
			throw new JweException("Ugyldig felt i tilgangsfila: " + what);
		}
	}

	List<String> kids() {
		return file.recipients().stream().map(e -> e.header().kid()).toList();
	}

	/** Opnar innhaldet. Kallaren må overskriva resultatet etter bruk. */
	byte[] decrypt(String kid, KeyDeriver key) throws JweException, MachineKeyException {
		var entry = file.recipients().stream().filter(e -> e.header().kid().equals(kid)).findFirst() //
				.orElseThrow(() -> new JweException("Ukjend mottakar"));
		byte[] kek = null;
		byte[] cek = null;
		try {
			kek = key.deriveSha256(entry.header().epk().toKey(), KDF_PREPEND.clone(), KDF_APPEND.clone());
			if (kek == null || kek.length != 32) {
				throw new MachineKeyException("Plattformlaget gav ein nøkkel med feil lengd");
			}
			var unwrap = Cipher.getInstance("AESWrap");
			unwrap.init(Cipher.UNWRAP_MODE, new SecretKeySpec(kek, "AES"));
			cek = unwrap.unwrap(entry.encryptedKey(), "AES", Cipher.SECRET_KEY).getEncoded();
			var cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(8 * GCM_TAG_LENGTH, file.iv()));
			cipher.updateAAD(file.protectedHeader().getBytes(StandardCharsets.US_ASCII));
			cipher.update(file.ciphertext());
			return cipher.doFinal(file.tag());
		} catch (GeneralSecurityException e) {
			throw new JweException("Denne maskina kan ikkje opna USB-eininga", e);
		} finally {
			if (kek != null) {
				Arrays.fill(kek, (byte) 0);
			}
			if (cek != null) {
				Arrays.fill(cek, (byte) 0);
			}
		}
	}
}
