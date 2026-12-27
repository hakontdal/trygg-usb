// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Koding av bytar som nynorske ord. Kodinga er den same som i BIP-39: 11 bit per ord og 8 bit kontrollsum.
 * Ordlista er vår eiga, og PBKDF2-steget i BIP-39 er ikkje med.
 *
 * <p>Lista er fast. Blir eitt einaste ord endra eller flytta, sluttar alle gjenopprettingsord som er skrivne ned, å verka.
 */
public final class RecoveryWords {

	/** SHA-256 av ordlistefila, òg skriven i docs/nokkeldesign.md. */
	static final String LIST_SHA256 = "38956a01f54431d2de11a8a82b423ff206098c27678b8dcb8264ddc88de2a5f4";

	private static final List<String> WORDS = load();
	private static final Map<String, Integer> INDEX = index();

	private RecoveryWords() {
	}

	/** Heile ordlista, til bruk for autofullføring. */
	public static List<String> wordList() {
		return WORDS;
	}

	/** 32 byte blir til 24 ord, med 8 bit kontrollsum. */
	static List<String> encode(byte[] entropy) {
		if (entropy.length != 32) {
			throw new IllegalArgumentException("Venta 32 byte");
		}
		var bits = Arrays.copyOf(entropy, 33);
		bits[32] = sha256(entropy)[0];
		var words = words(bits, 24);
		Arrays.fill(bits, (byte) 0);
		return words;
	}

	/** Dei første {@code count * 11} bitane som ord. */
	static List<String> words(byte[] data, int count) {
		var out = new ArrayList<String>(count);
		for (int i = 0; i < count; i++) {
			int value = 0;
			for (int bit = i * 11; bit < (i + 1) * 11; bit++) {
				value = value << 1 | (data[bit / 8] >> (7 - bit % 8) & 1);
			}
			out.add(WORDS.get(value));
		}
		return List.copyOf(out);
	}

	static List<String> split(String text) {
		var trimmed = normalize(text);
		return trimmed.isEmpty() ? List.of() : List.of(trimmed.split("[\\s,;]+"));
	}

	/** Same ord skrive med eller utan æ, ø og å, og med store eller små bokstavar. */
	static boolean same(String expected, String typed) {
		return fold(normalize(expected)).equals(fold(normalize(typed)));
	}

	/** macOS kan gi å som to teikn (a og ring). NFC gjer det om til eitt. */
	private static String normalize(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFC).strip().toLowerCase(Locale.ROOT);
	}

	/** Lèt brukaren skriva orda på eit tastatur utan æ, ø og å. Ingen ord i lista blir like av dette. */
	private static String fold(String word) {
		return word.replace('æ', 'a').replace('ø', 'o').replace('å', 'a');
	}

	static byte[] decode(String text) throws TryggUsbException {
		var words = split(text);
		for (int i = 0; i < words.size(); i++) {
			if (!INDEX.containsKey(fold(words.get(i)))) {
				throw new TryggUsbException(TryggUsbException.Code.WRONG_WORDS, "Ord nummer " + (i + 1) + " finst ikkje i ordlista. Sjekk skrivemåten.");
			}
		}
		if (words.size() != 24) {
			throw new TryggUsbException(TryggUsbException.Code.WRONG_WORDS, "Du har skrive " + words.size() + " ord. Det skal vera 24.");
		}
		var bits = new byte[33];
		try {
			for (int i = 0; i < 24; i++) {
				int value = INDEX.get(fold(words.get(i)));
				for (int b = 0; b < 11; b++) {
					if ((value >> (10 - b) & 1) == 1) {
						int pos = i * 11 + b;
						bits[pos / 8] |= (byte) (1 << (7 - pos % 8));
					}
				}
			}
			var entropy = Arrays.copyOf(bits, 32);
			if (sha256(entropy)[0] != bits[32]) {
				Arrays.fill(entropy, (byte) 0);
				throw new TryggUsbException(TryggUsbException.Code.WRONG_WORDS, "Orda passar ikkje saman. Eitt ord er truleg feil, eller rekkjefølgja er feil.");
			}
			return entropy;
		} finally {
			Arrays.fill(bits, (byte) 0);
		}
	}

	private static byte[] sha256(byte[] data) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(data);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Map<String, Integer> index() {
		var map = new HashMap<String, Integer>();
		for (int i = 0; i < WORDS.size(); i++) {
			map.put(fold(WORDS.get(i)), i);
		}
		if (map.size() != WORDS.size()) {
			throw new IllegalStateException("Ordlista har ord som er like utan æ, ø og å");
		}
		return Map.copyOf(map);
	}

	private static List<String> load() {
		try (var in = RecoveryWords.class.getResourceAsStream("ordliste-nn.txt")) {
			if (in == null) {
				throw new IllegalStateException("Ordlista manglar i programmet");
			}
			var bytes = in.readAllBytes();
			if (!HexFormat.of().formatHex(sha256(bytes)).equals(LIST_SHA256)) {
				throw new IllegalStateException("Ordlista i programmet er endra");
			}
			var list = new String(bytes, StandardCharsets.UTF_8).lines().toList();
			if (list.size() != 2048) {
				throw new IllegalStateException("Ordlista har feil lengd: " + list.size());
			}
			return list;
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
