// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.testing.FakePlatform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PipedReader;
import java.io.PipedWriter;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class CliTest {

	private static String run(FakePlatform platform, int expected, String input, String... args) {
		var out = new ByteArrayOutputStream();
		int code = new Cli(platform, new BufferedReader(new StringReader(input)), new PrintStream(out, true, StandardCharsets.UTF_8)).run(args);
		var text = out.toString(StandardCharsets.UTF_8);
		assertEquals(expected, code, text);
		return text;
	}

	/** Les orda frå skjermen og svarar på kontrollspørsmåla, slik ein brukar gjer. */
	private static String create(FakePlatform platform, Path usb) throws Exception {
		var out = new ByteArrayOutputStream();
		var answers = new PipedWriter();
		var in = new BufferedReader(new PipedReader(answers));
		var done = new int[]{-1};
		var thread = new Thread(() -> done[0] = new Cli(platform, in, new PrintStream(out, true, StandardCharsets.UTF_8)).run("opprett", usb.toString()));
		thread.start();
		var asked = Pattern.compile("Ord nummer (\\d+): $");
		String[] words = null;
		for (int i = 0; i < 4; i++) {
			java.util.regex.Matcher m;
			String screen;
			long deadline = System.currentTimeMillis() + 20_000;
			do {
				Thread.sleep(20);
				screen = out.toString(StandardCharsets.UTF_8);
				m = asked.matcher(screen);
				assertTrue(System.currentTimeMillis() < deadline, screen);
			} while (!m.find() || screen.split("Ord nummer").length != i + 2);
			if (words == null) {
				words = Pattern.compile("\\d+\\. (\\p{L}+)").matcher(screen).results().map(r -> r.group(1)).toArray(String[]::new);
				assertEquals(24, words.length);
			}
			answers.write(words[Integer.parseInt(m.group(1)) - 1] + "\n");
			answers.flush();
		}
		answers.write("\n");
		answers.flush();
		thread.join(20_000);
		assertEquals(0, done[0], out.toString(StandardCharsets.UTF_8));
		return String.join(" ", words);
	}

	@Test
	void heileVegen(@TempDir Path temp) throws Exception {
		var usb = Files.createDirectory(temp.resolve("usb"));
		var a = new FakePlatform("Maskin A", temp.resolve("a"));
		var b = new FakePlatform("Maskin B", temp.resolve("b"));
		assertTrue(run(a, 0, "", "sjolvtest").contains("BESTÅTT"));
		assertEquals(0, a.keys.count());
		run(a, 2, "", "tull");
		run(a, 1, "", "opna", usb.toString());

		var words = create(a, usb);
		assertTrue(run(a, 0, "\n", "opna", usb.toString()).contains("open på"));
		assertTrue(run(b, 1, "", "opna", usb.toString()).contains("NO_ACCESS"));
		assertTrue(run(b, 0, words + "\n", "legg-til", usb.toString()).contains("Maskin A"));

		var list = run(a, 0, "", "maskiner", usb.toString());
		var kidB = Pattern.compile("(m\\.\\S+)  Maskin B").matcher(list).results().findFirst().orElseThrow().group(1);
		run(a, 0, "\n", "fjern", usb.toString(), kidB); // Enter betyr nei
		run(b, 0, "\n", "opna", usb.toString());
		assertTrue(run(a, 0, "ja\n", "fjern", usb.toString(), kidB).contains("Nye kontrollord"));
		run(b, 1, "", "opna", usb.toString());
	}
}
