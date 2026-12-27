// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import org.bouncycastle.crypto.ec.CustomNamedCurves;
import org.bouncycastle.math.ec.FixedPointCombMultiplier;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;

/** Hjelpemetodar for den elliptiske kurva P-256. Sjølve utrekningane gjer Java og Bouncy Castle. */
public final class P256 {

	public static final int COORDINATE_LENGTH = 32;
	static final ECParameterSpec PARAMS;
	private static final BigInteger P;

	static {
		try {
			var params = AlgorithmParameters.getInstance("EC");
			params.init(new ECGenParameterSpec("secp256r1"));
			PARAMS = params.getParameterSpec(ECParameterSpec.class);
			P = ((ECFieldFp) PARAMS.getCurve().getField()).getP();
		} catch (GeneralSecurityException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private P256() {
	}

	static KeyPair generate() throws GeneralSecurityException {
		var generator = KeyPairGenerator.getInstance("EC");
		generator.initialize(new ECGenParameterSpec("secp256r1"));
		return generator.generateKeyPair();
	}

	/** Lagar ein offentleg nøkkel, men berre når punktet ligg på kurva. */
	public static ECPublicKey publicKey(byte[] x, byte[] y) throws InvalidKeyException {
		if (x == null || y == null || x.length != COORDINATE_LENGTH || y.length != COORDINATE_LENGTH) {
			throw new InvalidKeyException("Koordinatane har feil lengd");
		}
		var bx = new BigInteger(1, x);
		var by = new BigInteger(1, y);
		if (bx.compareTo(P) >= 0 || by.compareTo(P) >= 0) {
			throw new InvalidKeyException("Koordinat utanfor P-256");
		}
		var a = PARAMS.getCurve().getA();
		var b = PARAMS.getCurve().getB();
		var right = bx.pow(3).add(a.multiply(bx)).add(b).mod(P);
		if (!by.multiply(by).mod(P).equals(right)) {
			throw new InvalidKeyException("Punktet ligg ikkje på P-256");
		}
		try {
			return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(bx, by), PARAMS));
		} catch (GeneralSecurityException e) {
			throw new InvalidKeyException("Ugyldig P-256-nøkkel", e);
		}
	}

	/** Frå X9.63 ukomprimert form: 04 || x || y, 65 byte. */
	public static ECPublicKey fromUncompressed(byte[] encoded) throws InvalidKeyException {
		if (encoded == null || encoded.length != 1 + 2 * COORDINATE_LENGTH || encoded[0] != 0x04) {
			throw new InvalidKeyException("Venta ukomprimert P-256-punkt på 65 byte");
		}
		var x = new byte[COORDINATE_LENGTH];
		var y = new byte[COORDINATE_LENGTH];
		System.arraycopy(encoded, 1, x, 0, COORDINATE_LENGTH);
		System.arraycopy(encoded, 1 + COORDINATE_LENGTH, y, 0, COORDINATE_LENGTH);
		return publicKey(x, y);
	}

	/** Til X9.63 ukomprimert form: 04 || x || y, 65 byte. */
	public static byte[] toUncompressed(ECPublicKey key) {
		var out = new byte[1 + 2 * COORDINATE_LENGTH];
		out[0] = 0x04;
		System.arraycopy(x(key), 0, out, 1, COORDINATE_LENGTH);
		System.arraycopy(y(key), 0, out, 1 + COORDINATE_LENGTH, COORDINATE_LENGTH);
		return out;
	}

	/** Kontrollerer ein nøkkel som kjem utanfrå, til dømes frå plattformlaget. */
	static ECPublicKey validated(ECPublicKey key) throws InvalidKeyException {
		if (key == null) {
			throw new InvalidKeyException("Nøkkelen manglar");
		}
		return publicKey(x(key), y(key));
	}

	static byte[] x(ECPublicKey key) {
		return toFixed(key.getW().getAffineX());
	}

	static byte[] y(ECPublicKey key) {
		return toFixed(key.getW().getAffineY());
	}

	/** Sann når verdien er mellom 1 og n − 1. */
	static boolean isValidScalar(byte[] d) {
		var value = new BigInteger(1, d);
		return d.length == COORDINATE_LENGTH && value.signum() > 0 && value.compareTo(PARAMS.getOrder()) < 0;
	}

	static ECPrivateKey privateKey(byte[] d) throws GeneralSecurityException {
		if (!isValidScalar(d)) {
			throw new InvalidKeyException("Privat verdi utanfor P-256");
		}
		return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(new BigInteger(1, d), PARAMS));
	}

	static ECPublicKey publicFromPrivate(byte[] d) throws InvalidKeyException {
		if (!isValidScalar(d)) {
			throw new InvalidKeyException("Privat verdi utanfor P-256");
		}
		var curve = CustomNamedCurves.getByName("secp256r1");
		var point = new FixedPointCombMultiplier().multiply(curve.getG(), new BigInteger(1, d)).normalize();
		return publicKey(toFixed(point.getAffineXCoord().toBigInteger()), toFixed(point.getAffineYCoord().toBigInteger()));
	}

	static byte[] toFixed(BigInteger value) {
		var raw = value.toByteArray();
		var out = new byte[COORDINATE_LENGTH];
		int length = Math.min(raw.length, COORDINATE_LENGTH);
		if (value.signum() < 0 || value.bitLength() > 8 * COORDINATE_LENGTH) {
			throw new IllegalArgumentException("Verdien får ikkje plass i 32 byte");
		}
		System.arraycopy(raw, raw.length - length, out, COORDINATE_LENGTH - length, length);
		return out;
	}
}
