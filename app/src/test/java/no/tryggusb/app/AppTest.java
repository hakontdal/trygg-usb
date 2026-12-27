// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class AppTest {

	@TempDir
	Path tmp;

	@Test
	void secondStartWakesTheFirst() throws Exception {
		var first = SingleInstance.acquire(tmp);
		assertNotNull(first);
		var shown = new CountDownLatch(1);
		first.listen(shown::countDown);
		assertNull(SingleInstance.acquire(tmp));
		assertTrue(shown.await(5, TimeUnit.SECONDS));
		first.close();
		var again = SingleInstance.acquire(tmp);
		assertNotNull(again);
		again.close();
	}

	@Test
	void namesAreNeverHtml() {
		assertNull(Ui.label("<html><b>x").getClientProperty("html"));
	}

	@Test
	void unexpectedErrorsDoNotLeakDetails() {
		assertFalse(MainWindow.errorText(new java.nio.file.NoSuchFileException("/hemmeleg.txt")).contains("hemmeleg"));
	}

	/** Går gjennom heile oppretting i vindauget: feil ord, så rette ord. */
	@Test
	void createFlowRejectsWrongWords() throws Exception {
		assumeFalse(GraphicsEnvironment.isHeadless());
		var window = new MainWindow[1];
		SwingUtilities.invokeAndWait(() -> {
			window[0] = Demo.window();
			window[0].setSize(600, 640);
			window[0].setVisible(true);
		});
		SwingUtilities.invokeAndWait(() -> window[0].setWarnings(List.of("WinFsp manglar.")));
		assertTrue(find(window[0], JTextArea.class).stream().anyMatch(t -> t.getText().equals("WinFsp manglar.")));
		snapshot(window[0], "hovud");
		click(window[0], "Ta i bruk TryggUSB …");
		click(dialog(d -> has(d, "Hald fram")), "Hald fram");
		var words = dialog(d -> has(d, "Eg har skrive dei ned"));
		snapshot(words, "ord");
		click(words, "Eg har skrive dei ned");
		var confirm = dialog(d -> has(d, "Fullfør"));
		click(confirm, "Fullfør");
		await(() -> find(confirm, JLabel.class).stream().anyMatch(l -> l.getText().startsWith("Minst eitt ord er feil")));
		snapshot(confirm, "kontroll");
		SwingUtilities.invokeAndWait(() -> {
			var fields = find(confirm, JTextField.class);
			int[] positions = {3, 8, 15, 22};
			for (int i = 0; i < 4; i++) {
				fields.get(i).setText(" " + Demo.WORDS.get(positions[i] - 1).toUpperCase());
			}
		});
		click(confirm, "Fullfør");
		await(() -> !confirm.isShowing());

		click(window[0], "Maskiner …");
		var machines = dialog(d -> has(d, "Lukk"));
		snapshot(machines, "maskiner");
		assertEquals(1, find(machines, JButton.class).stream().filter(b -> b.getText().equals("Fjern …")).count());
		SwingUtilities.invokeAndWait(() -> {
			var remove = find(machines, JButton.class).stream().filter(b -> b.getText().equals("Fjern …")).findFirst().orElseThrow();
			var row = find(machines, JLabel.class).stream().filter(l -> l.getText().contains("Lur PC")).findFirst().orElseThrow();
			int middle = remove.getY() + remove.getHeight() / 2;
			assertTrue(middle > row.getY() && middle < row.getY() + row.getHeight(), "«Fjern» må stå på same rad som maskina");
		});
		click(machines, "Lukk");
		await(() -> !machines.isShowing());
		SwingUtilities.invokeAndWait(window[0]::dispose);
	}

	private interface Check {
		boolean ok();
	}

	private static void await(Check check) throws Exception {
		for (int i = 0; i < 100; i++) {
			boolean[] ok = {false};
			SwingUtilities.invokeAndWait(() -> ok[0] = check.ok());
			if (ok[0]) {
				return;
			}
			Thread.sleep(50);
		}
		fail("Venta for lenge");
	}

	private static JDialog dialog(Predicate<Container> match) throws Exception {
		var found = new JDialog[1];
		await(() -> {
			for (Window w : Window.getWindows()) {
				if (w instanceof JDialog d && d.isShowing() && match.test(d)) {
					found[0] = d;
				}
			}
			return found[0] != null;
		});
		return found[0];
	}

	private static boolean has(Container root, String button) {
		return find(root, JButton.class).stream().anyMatch(b -> button.equals(b.getText()));
	}

	private static void click(Container root, String button) throws Exception {
		await(() -> has(root, button));
		// invokeLater, fordi klikket kan opna ein modal dialog
		SwingUtilities.invokeLater(() -> find(root, JButton.class).stream().filter(b -> button.equals(b.getText())).findFirst().orElseThrow().doClick());
	}

	private static <T> List<T> find(Container root, Class<T> type) {
		var result = new ArrayList<T>();
		for (Component c : root.getComponents()) {
			if (type.isInstance(c)) {
				result.add(type.cast(c));
			}
			if (c instanceof Container inner) {
				result.addAll(find(inner, type));
			}
		}
		return result;
	}

	/** Lagrar bilete når -Dtryggusb.bilete=mappe er sett. */
	private static void snapshot(Window window, String name) throws Exception {
		String directory = System.getProperty("tryggusb.bilete");
		if (directory == null) {
			return;
		}
		Thread.sleep(300);
		SwingUtilities.invokeAndWait(() -> {
			var image = new BufferedImage(window.getWidth(), window.getHeight(), BufferedImage.TYPE_INT_RGB);
			window.paint(image.getGraphics());
			try {
				ImageIO.write(image, "png", new File(directory, name + ".png"));
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		});
	}
}
