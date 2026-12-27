// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import no.tryggusb.core.platform.MachineKey;
import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MachineKeyProvider;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Brukar Secure Enclave gjennom Swift-programmet trygg-nokkel (protokoll A i grensesnitt.md).
 * Kvart kall startar programmet på nytt, så det ligg ikkje noko i bakgrunnen med tilgang til nøklar.
 */
final class HelperKeyProvider implements MachineKeyProvider {

	private final Path helper;
	private final Commands commands;

	HelperKeyProvider(Path helper) {
		this(helper, Commands.system(20));
	}

	HelperKeyProvider(Path helper, Commands commands) {
		this.helper = helper.toAbsolutePath();
		this.commands = commands;
	}

	@Override
	public boolean isAvailable() {
		return unavailableReason().isEmpty();
	}

	@Override
	public String unavailableReason() {
		if (!Files.isExecutable(helper)) {
			return "Hjelpeprogrammet trygg-nokkel manglar. Installer TryggUSB på nytt.";
		}
		try {
			var reply = call(request("info"));
			return reply.has("available") && reply.get("available").getAsBoolean() ? "" : "Denne Mac-en har ikkje Secure Enclave.";
		} catch (MachineKeyException | RuntimeException e) {
			return "Fekk ikkje kontakt med Secure Enclave.";
		}
	}

	@Override
	public MachineKey create(String kid) throws MachineKeyException {
		var request = request("create");
		request.addProperty("kid", kid);
		var reply = call(request);
		return new HelperKey(text(reply, "keyRef"), decodePoint(binary(reply, "publicKey")));
	}

	@Override
	public MachineKey load(String keyRef) throws MachineKeyException {
		var request = request("load");
		request.addProperty("keyRef", keyRef);
		return new HelperKey(keyRef, decodePoint(binary(call(request), "publicKey")));
	}

	@Override
	public void delete(String keyRef) throws MachineKeyException {
		var request = request("delete");
		request.addProperty("keyRef", keyRef);
		call(request);
	}

	private static JsonObject request(String op) {
		var request = new JsonObject();
		request.addProperty("op", op);
		return request;
	}

	private JsonObject call(JsonObject request) throws MachineKeyException {
		byte[] output = null;
		try {
			var result = commands.run((request + "\n").getBytes(StandardCharsets.UTF_8), List.of(helper.toString()));
			output = result.stdout();
			var reply = JsonParser.parseString(new String(output, StandardCharsets.UTF_8)).getAsJsonObject();
			if (reply.has("ok") && reply.get("ok").getAsBoolean()) {
				return reply;
			}
			throw new MachineKeyException(text(reply, "message"));
		} catch (IOException | JsonParseException | IllegalStateException e) {
			// Feilen kan innehalda svaret frå hjelparen, så han blir ikkje teken med vidare.
			throw new MachineKeyException("Hjelpeprogrammet trygg-nokkel svara ikkje som venta");
		} finally {
			if (output != null) {
				Arrays.fill(output, (byte) 0);
			}
		}
	}

	private static String text(JsonObject reply, String name) throws MachineKeyException {
		var value = reply.get(name);
		if (value == null || !value.isJsonPrimitive()) {
			throw new MachineKeyException("Svaret frå trygg-nokkel manglar " + name);
		}
		return value.getAsString();
	}

	private static byte[] binary(JsonObject reply, String name) throws MachineKeyException {
		try {
			return Base64.getDecoder().decode(text(reply, name));
		} catch (IllegalArgumentException e) {
			throw new MachineKeyException("Svaret frå trygg-nokkel har ugyldig " + name);
		}
	}

	/** X9.63 ukomprimert: 04, x (32 byte), y (32 byte). */
	static byte[] encodePoint(ECPublicKey key) {
		byte[] encoded = new byte[65];
		encoded[0] = 4;
		copyUnsigned(key.getW().getAffineX(), encoded, 1);
		copyUnsigned(key.getW().getAffineY(), encoded, 33);
		return encoded;
	}

	private static void copyUnsigned(BigInteger value, byte[] target, int offset) {
		byte[] bytes = value.toByteArray();
		int skip = Math.max(0, bytes.length - 32);
		int length = bytes.length - skip;
		System.arraycopy(bytes, skip, target, offset + 32 - length, length);
	}

	static ECPublicKey decodePoint(byte[] encoded) throws MachineKeyException {
		if (encoded.length != 65 || encoded[0] != 4) {
			throw new MachineKeyException("Ugyldig offentleg nøkkel frå trygg-nokkel");
		}
		try {
			var parameters = AlgorithmParameters.getInstance("EC");
			parameters.init(new ECGenParameterSpec("secp256r1"));
			var point = new ECPoint(new BigInteger(1, encoded, 1, 32), new BigInteger(1, encoded, 33, 32));
			var spec = new ECPublicKeySpec(point, parameters.getParameterSpec(ECParameterSpec.class));
			return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(spec);
		} catch (GeneralSecurityException e) {
			throw new MachineKeyException("Ugyldig offentleg nøkkel frå trygg-nokkel");
		}
	}

	private final class HelperKey implements MachineKey {

		private final String keyRef;
		private final ECPublicKey publicKey;

		HelperKey(String keyRef, ECPublicKey publicKey) {
			this.keyRef = keyRef;
			this.publicKey = publicKey;
		}

		@Override
		public String keyRef() {
			return keyRef;
		}

		@Override
		public ECPublicKey publicKey() {
			return publicKey;
		}

		@Override
		public byte[] deriveSha256(ECPublicKey peer, byte[] prepend, byte[] append) throws MachineKeyException {
			var base64 = Base64.getEncoder();
			var request = request("derive");
			request.addProperty("keyRef", keyRef);
			request.addProperty("peerPublicKey", base64.encodeToString(encodePoint(peer)));
			request.addProperty("prepend", base64.encodeToString(prepend));
			request.addProperty("append", base64.encodeToString(append));
			byte[] key = binary(call(request), "key");
			if (key.length != 32) {
				throw new MachineKeyException("trygg-nokkel gav feil nøkkellengd");
			}
			return key;
		}

		@Override
		public void close() {
			// Ingenting er ope mellom kalla.
		}
	}
}
