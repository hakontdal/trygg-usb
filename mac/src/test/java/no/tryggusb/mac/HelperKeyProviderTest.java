// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import no.tryggusb.core.platform.MachineKeyException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.util.Base64;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class HelperKeyProviderTest {

	private final SoftwareHelper helper = new SoftwareHelper();
	private final HelperKeyProvider provider = new HelperKeyProvider(Path.of("/app/trygg-nokkel"), helper);

	private static final byte[] PREPEND = {0, 0, 0, 1};

	@Test
	void createdKeyCanBeLoadedAndDerivesTheSame() throws Exception {
		var created = provider.create("m.test");
		var loaded = provider.load(created.keyRef());
		var peer = provider.create("m.motpart").publicKey();
		assertEquals(created.publicKey(), loaded.publicKey());
		assertArrayEquals(created.deriveSha256(peer, PREPEND, new byte[0]), loaded.deriveSha256(peer, PREPEND, new byte[0]));
	}

	@Test
	void matchesTheTestVectorsIncludingLeadingZero() throws Exception {
		JsonObject vectors;
		try (var in = getClass().getResourceAsStream("/tilgang-v1.json")) {
			vectors = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
		var hex = HexFormat.of();
		var other = hex.parseHex(vectors.get("otherInfo").getAsString());
		var own = vectors.getAsJsonObject("payload").getAsJsonArray("recipients");
		var headers = vectors.getAsJsonObject("accessFile").getAsJsonArray("recipients");
		var parameters = AlgorithmParameters.getInstance("EC");
		parameters.init(new ECGenParameterSpec("secp256r1"));
		var spec = parameters.getParameterSpec(ECParameterSpec.class);
		for (int i = 0; i < 2; i++) {
			var vector = vectors.getAsJsonArray("recipients").get(i).getAsJsonObject();
			var secret = new BigInteger(vector.get("privateKey").getAsString(), 16);
			var privateKey = KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(secret, spec));
			var publicKey = jwk(own.get(i).getAsJsonObject().getAsJsonObject("jwk"));
			helper.keys.put("vektor", new SoftwareHelper.Entry(privateKey, publicKey));
			var peer = jwk(headers.get(i).getAsJsonObject().getAsJsonObject("header").getAsJsonObject("epk"));
			var key = provider.load("vektor");
			assertEquals(vector.get("kek").getAsString(), hex.formatHex(key.deriveSha256(peer, PREPEND, other)));
		}
	}

	private static ECPublicKey jwk(JsonObject jwk) {
		byte[] encoded = new byte[65];
		encoded[0] = 4;
		System.arraycopy(Base64.getUrlDecoder().decode(jwk.get("x").getAsString()), 0, encoded, 1, 32);
		System.arraycopy(Base64.getUrlDecoder().decode(jwk.get("y").getAsString()), 0, encoded, 33, 32);
		return SoftwareHelper.point(encoded);
	}

	@Test
	void secretsNeverReachTheCommandLine() throws Exception {
		var key = provider.create("m.test");
		key.deriveSha256(key.publicKey(), PREPEND, new byte[0]);
		assertEquals(java.util.List.of("/app/trygg-nokkel"), helper.lastCommand);
	}

	@Test
	void lostKeyAndGarbageBecomeMachineKeyException() {
		assertThrows(MachineKeyException.class, () -> provider.load("finst-ikkje"));
		for (String output : new String[]{"", "tull", "[]", "{\"ok\":true}", "{\"ok\":true,\"publicKey\":\"AAAA\"}"}) {
			var broken = new HelperKeyProvider(Path.of("/x"), (in, cmd) -> new Commands.Result(0, output.getBytes(StandardCharsets.UTF_8), ""));
			assertThrows(MachineKeyException.class, () -> broken.load("x"), output);
		}
		var failing = new HelperKeyProvider(Path.of("/x"), (in, cmd) -> {
			throw new IOException("borte");
		});
		assertThrows(MachineKeyException.class, () -> failing.create("x"));
	}

	@Test
	void missingHelperIsUnavailableNotAnError() {
		assertFalse(new HelperKeyProvider(Path.of("/finst/ikkje")).isAvailable());
	}
}
