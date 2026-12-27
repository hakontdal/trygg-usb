// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JWEObjectJSON;
import com.nimbusds.jose.crypto.MultiDecrypter;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.util.Base64URL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Kontrollerer formatet mot testvektorane og mot eit uavhengig JWE-bibliotek. */
class FormatTest {

	private static final HexFormat HEX = HexFormat.of();
	private static final ObjectMapper JSON = new ObjectMapper();
	private static JsonNode vector;

	@BeforeAll
	static void read() throws Exception {
		try (var in = FormatTest.class.getResourceAsStream("tilgang-v1.json")) {
			vector = JSON.readTree(in);
		}
	}

	private static KeyDeriver software(byte[] scalar) {
		return (peer, prepend, append) -> {
			try {
				return SoftwareEcdh.deriveSha256(P256.privateKey(scalar), peer, prepend, append);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
		};
	}

	@Test
	void vektorOpnarForBeggeMottakarane() throws Exception {
		assertEquals(vector.get("otherInfo").asText(), HEX.formatHex(Jwe.KDF_APPEND));
		var jwe = Jwe.parse(JSON.writeValueAsBytes(vector.get("accessFile")));
		for (var r : vector.get("recipients")) {
			var scalar = HEX.parseHex(r.get("privateKey").asText());
			var epk = P256.publicFromPrivate(HEX.parseHex(r.get("epkPrivate").asText()));
			assertEquals(r.get("kek").asText(), HEX.formatHex(SoftwareEcdh.deriveSha256(P256.privateKey(scalar), epk, Jwe.KDF_PREPEND, Jwe.KDF_APPEND)));

			var content = AccessContent.fromJson(jwe.decrypt(r.get("kid").asText(), software(scalar)));
			assertEquals(1, content.gen());
			assertEquals(vector.get("keyId").asText(), HEX.formatHex(content.current().keyId()));
			assertEquals(vector.get("keyIdWords").asText(), String.join(" ", AccessContent.keyWords(content.current().keyId())));
			// skriv vi innhaldet ut att, er det same JSON
			assertEquals(vector.get("payload"), JSON.readTree(content.toJson()));
		}
		assertTrue(vector.get("recipients").get(0).get("z").asText().startsWith("00"), "vektoren skal ha leiande null i Z");
	}

	@Test
	void gjenopprettingsord() throws Exception {
		var scalar = HEX.parseHex(vector.get("recipients").get(1).get("privateKey").asText());
		var words = vector.get("recoveryWords").asText();
		assertEquals(words, String.join(" ", RecoveryWords.encode(scalar)));
		assertArrayEquals(scalar, RecoveryWords.decode("  " + words.toUpperCase().replace(" ", " \n ") + " "));

		var list = words.split(" ");
		assertWrong(String.join(" ", Arrays.copyOf(list, 23)), "23");
		var typo = list.clone();
		typo[4] = "finstikkje";
		assertWrong(String.join(" ", typo), "nummer 5");
		var swapped = list.clone();
		swapped[0] = list[1];
		swapped[1] = list[0];
		assertWrong(String.join(" ", swapped), "passar ikkje saman");
		assertWrong("", "0 ord");
	}

	@Test
	void ordlistaErFast() throws Exception {
		var list = RecoveryWords.wordList();
		assertEquals(2048, list.size());
		// Endrar nokon lista, sluttar orda folk har på papir, å verka. Då skal testen feila.
		assertEquals("38956a01f54431d2de11a8a82b423ff206098c27678b8dcb8264ddc88de2a5f4", RecoveryWords.LIST_SHA256);
		var prefixes = new java.util.HashSet<String>();
		for (var word : list) {
			assertTrue(word.matches("[a-zæøå]{3,8}"), word);
			var plain = word.replace('æ', 'a').replace('ø', 'o').replace('å', 'a');
			assertTrue(prefixes.add(plain.substring(0, Math.min(4, plain.length()))), word);
		}
	}

	@Test
	void ordUtanÆØÅ() throws Exception {
		var random = new SecureRandom();
		for (int i = 0; i < 200; i++) {
			var scalar = new byte[32];
			random.nextBytes(scalar);
			var words = String.join(" ", RecoveryWords.encode(scalar));
			assertArrayEquals(scalar, RecoveryWords.decode(words));
			assertArrayEquals(scalar, RecoveryWords.decode(words.replace('æ', 'a').replace('ø', 'o').replace('å', 'a')));
			assertArrayEquals(scalar, RecoveryWords.decode(java.text.Normalizer.normalize(words, java.text.Normalizer.Form.NFD).toUpperCase()));
		}
		assertTrue(RecoveryWords.same("gåsunge", " GASUNGE "));
		assertFalse(RecoveryWords.same("gåsunge", "gås"));
	}

	private static void assertWrong(String words, String expected) {
		var e = assertThrows(TryggUsbException.class, () -> RecoveryWords.decode(words));
		assertEquals(TryggUsbException.Code.WRONG_WORDS, e.code());
		assertTrue(e.getMessage().contains(expected), e.getMessage());
	}

	@Test
	void nimbusOpnarFilaVår() throws Exception {
		var random = new SecureRandom();
		var plain = "{\"prøve\":1}".getBytes(StandardCharsets.UTF_8);
		for (int i = 0; i < 300; i++) { // nok rundar til at Z av og til startar med null
			var a = P256.generate();
			var b = P256.generate();
			var kidA = "m.AAAAAAAAAAAAAAAAAAAAAA";
			var kidB = "r.BBBBBBBBBBBBBBBBBBBBBB";
			var file = Jwe.encrypt(plain, List.of(new Jwe.Recipient(kidA, (ECPublicKey) a.getPublic()), new Jwe.Recipient(kidB, (ECPublicKey) b.getPublic())), random);
			var parsed = JWEObjectJSON.parse(new String(file, StandardCharsets.UTF_8));
			var jwk = new ECKey.Builder(Curve.P_256, (ECPublicKey) b.getPublic()).privateKey((ECPrivateKey) b.getPrivate()).keyID(kidB).build();
			parsed.decrypt(new MultiDecrypter(jwk, Set.of("tryggusb.v")));
			assertArrayEquals(plain, parsed.getPayload().toBytes());
		}
	}

	@Test
	void kvarEndraByteBlirAvvist() throws Exception {
		var original = JSON.writeValueAsBytes(vector.get("accessFile"));
		var r = vector.get("recipients").get(0);
		var key = software(HEX.parseHex(r.get("privateKey").asText()));
		var kid = r.get("kid").asText();
		var otherRecipient = new String(original, StandardCharsets.UTF_8).indexOf(vector.get("recipients").get(1).get("kid").asText());
		assertTrue(otherRecipient > 0);
		var expected = Jwe.parse(original).decrypt(kid, key);
		int accepted = 0;
		for (int i = 0; i < original.length; i++) {
			var changed = original.clone();
			changed[i] ^= 1;
			try {
				var out = Jwe.parse(changed).decrypt(kid, key);
				// Innpakkinga til den andre mottakaren er ikkje med i kontrollkoden (slik er JWE).
				// Då skal innhaldet framleis vera nøyaktig det same for denne mottakaren.
				assertArrayEquals(expected, out);
				assertTrue(i > otherRecipient - 100, "endring på plass " + i + " vart godteken");
				accepted++;
			} catch (Jwe.JweException e) {
				// rett
			}
		}
		assertTrue(accepted < 400, "for mange godtekne endringar: " + accepted);
	}

	@Test
	void ukjendeFeltBlirAvviste() throws Exception {
		assertRejected(f -> f.put("unprotected", "x"));
		assertRejected(f -> f.put("aad", "eA"));
		assertRejected(f -> ((ObjectNode) f.get("recipients").get(0).get("header")).put("apu", "eA"));
		assertRejected(f -> ((ObjectNode) f.get("recipients").get(0).get("header")).put("alg", "ECDH-ES"));
		assertRejected(f -> ((ObjectNode) f.get("recipients").get(1).get("header")).put("kid", f.get("recipients").get(0).get("header").get("kid").asText()));
		assertRejected(f -> f.put("protected", Base64URL.encode("{\"enc\":\"A256GCM\",\"cty\":\"json\",\"crit\":[\"tryggusb.v\"],\"tryggusb.v\":2}").toString()));
		assertRejected(f -> f.put("protected", Base64URL.encode("{\"enc\":\"A256GCM\",\"cty\":\"json\",\"zip\":\"DEF\",\"crit\":[\"tryggusb.v\"],\"tryggusb.v\":1}").toString()));
		assertRejected(f -> f.put("protected", Base64URL.encode("{\"enc\":\"A256GCM\",\"cty\":\"json\",\"crit\":[\"tryggusb.v\",\"exp\"],\"tryggusb.v\":1}").toString()));
		// punkt utanfor kurva
		assertRejected(f -> {
			var epk = (ObjectNode) f.get("recipients").get(0).get("header").get("epk");
			epk.put("y", epk.get("x").asText());
		});
		assertThrows(Jwe.JweException.class, () -> Jwe.parse(new byte[Jwe.MAX_FILE_SIZE + 1]));
		var random = new Random(1);
		for (int i = 0; i < 2000; i++) {
			var junk = new byte[random.nextInt(200)];
			random.nextBytes(junk);
			assertThrows(Jwe.JweException.class, () -> Jwe.parse(junk));
		}
	}

	private static void assertRejected(java.util.function.Consumer<ObjectNode> change) throws Exception {
		ObjectNode file = vector.get("accessFile").deepCopy();
		change.accept(file);
		var bytes = JSON.writeValueAsBytes(file);
		assertThrows(Jwe.JweException.class, () -> Jwe.parse(bytes));
	}

	@Test
	void ugyldigInnhaldBlirAvvist() throws Exception {
		assertInvalid(p -> p.put("v", 2));
		assertInvalid(p -> p.put("gen", 0));
		assertInvalid(p -> p.put("gen", 1.5));
		assertInvalid(p -> p.put("gen", "1"));
		assertInvalid(p -> p.put("stickId", "AAAA"));
		assertInvalid(p -> p.put("ekstra", 1));
		assertInvalid(p -> p.remove("trash"));
		assertInvalid(p -> ((ObjectNode) p.get("current")).put("dir", "../vault-0000000000000000"));
		assertInvalid(p -> ((ObjectNode) p.get("current")).put("keyId", Base64URL.encode(new byte[32]).toString()));
		assertInvalid(p -> p.putArray("trash").add(p.get("current").get("dir").asText()));
		assertInvalid(p -> p.putArray("trash").add("Dokument"));
		assertInvalid(p -> ((ObjectNode) p.get("recipients").get(0)).put("name", "linje\nskift"));
		assertInvalid(p -> ((ObjectNode) p.get("recipients").get(0)).put("name", "snudd\u202Etekst"));
		assertInvalid(p -> ((ObjectNode) p.get("recipients").get(1)).put("type", "machine"));
		assertInvalid(p -> ((ObjectNode) p.get("recipients").get(0)).put("addedAt", "i går"));
		assertInvalid(p -> p.set("next", p.get("current")));
	}

	private static void assertInvalid(java.util.function.Consumer<ObjectNode> change) throws Exception {
		ObjectNode payload = vector.get("payload").deepCopy();
		change.accept(payload);
		var bytes = JSON.writeValueAsBytes(payload);
		assertThrows(AccessContent.InvalidContentException.class, () -> AccessContent.fromJson(bytes));
	}

	@Test
	void punktPåKurva() throws Exception {
		var key = (ECPublicKey) P256.generate().getPublic();
		assertEquals(key.getW(), P256.fromUncompressed(P256.toUncompressed(key)).getW());
		assertThrows(InvalidKeyException.class, () -> P256.publicKey(new byte[32], new byte[32]));
		var ff = new byte[32];
		Arrays.fill(ff, (byte) 0xff);
		assertThrows(InvalidKeyException.class, () -> P256.publicKey(ff, ff));
	}

	@Test
	void maskinnamn() {
		assertEquals("Min Mac", AccessContent.cleanName(" Min\u202E Mac\n"));
		assertEquals("Utan namn", AccessContent.cleanName(null));
		assertEquals(64, AccessContent.cleanName("å".repeat(100)).length());
		assertEquals(64, AccessContent.cleanName("😀".repeat(100)).length());
	}
}
