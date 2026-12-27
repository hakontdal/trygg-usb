// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.crypto.KeyAgreement;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Protokoll A i programvare. Berre for testar: her ligg den private nøkkelen ope. */
final class SoftwareHelper implements Commands {

	record Entry(PrivateKey privateKey, ECPublicKey publicKey) {
	}

	final Map<String, Entry> keys = new HashMap<>();
	List<String> lastCommand;

	@Override
	public Result run(byte[] stdin, List<String> command) {
		lastCommand = command;
		var request = JsonParser.parseString(new String(stdin, StandardCharsets.UTF_8)).getAsJsonObject();
		String reply;
		try {
			// Swift skriv / som \/ i JSON. Det skal mottakaren tola.
			reply = answer(request).toString().replace("/", "\\/");
		} catch (GeneralSecurityException | RuntimeException e) {
			reply = "{\"ok\":false,\"error\":\"internal\",\"message\":\"testfeil\"}";
		}
		return new Result(0, (reply + "\n").getBytes(StandardCharsets.UTF_8), "");
	}

	private JsonObject answer(JsonObject request) throws GeneralSecurityException {
		var reply = new JsonObject();
		reply.addProperty("ok", true);
		var encoder = Base64.getEncoder();
		var decoder = Base64.getDecoder();
		switch (request.get("op").getAsString()) {
			case "info" -> reply.addProperty("available", true);
			case "create" -> {
				var generator = KeyPairGenerator.getInstance("EC");
				generator.initialize(new ECGenParameterSpec("secp256r1"));
				var pair = generator.generateKeyPair();
				String ref = encoder.encodeToString(("ref-" + keys.size()).getBytes(StandardCharsets.UTF_8));
				keys.put(ref, new Entry(pair.getPrivate(), (ECPublicKey) pair.getPublic()));
				reply.addProperty("keyRef", ref);
				reply.addProperty("publicKey", encoder.encodeToString(HelperKeyProvider.encodePoint((ECPublicKey) pair.getPublic())));
			}
			case "load" -> {
				var entry = keys.get(request.get("keyRef").getAsString());
				if (entry == null) {
					return failure("key_lost", "Nøkkelen er borte");
				}
				reply.addProperty("publicKey", encoder.encodeToString(HelperKeyProvider.encodePoint(entry.publicKey())));
			}
			case "derive" -> {
				var agreement = KeyAgreement.getInstance("ECDH");
				agreement.init(keys.get(request.get("keyRef").getAsString()).privateKey());
				agreement.doPhase(point(decoder.decode(request.get("peerPublicKey").getAsString())), true);
				var sha = MessageDigest.getInstance("SHA-256");
				sha.update(decoder.decode(request.get("prepend").getAsString()));
				sha.update(agreement.generateSecret());
				sha.update(decoder.decode(request.get("append").getAsString()));
				reply.addProperty("key", encoder.encodeToString(sha.digest()));
			}
			case "delete" -> keys.remove(request.get("keyRef").getAsString());
			default -> {
				return failure("bad_request", "Ukjend op");
			}
		}
		return reply;
	}

	private static JsonObject failure(String code, String message) {
		var reply = new JsonObject();
		reply.addProperty("ok", false);
		reply.addProperty("error", code);
		reply.addProperty("message", message);
		return reply;
	}

	static ECPublicKey point(byte[] encoded) {
		try {
			return HelperKeyProvider.decodePoint(encoded);
		} catch (no.tryggusb.core.platform.MachineKeyException e) {
			throw new IllegalArgumentException(e);
		}
	}
}
