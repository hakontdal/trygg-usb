// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.PreparedRecovery;
import no.tryggusb.core.TryggUsbException;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Viser dei 24 orda og kontrollerer fire av dei før noko blir skrive på eininga. */
final class RecoveryDialog {

	private RecoveryDialog() {
	}

	static void show(Window owner, String title, Ui.Work<PreparedRecovery> prepare, Runnable onDone) {
		Ui.background(prepare, prepared -> {
			boolean committed;
			try {
				committed = showWords(owner, title, prepared) && confirmWords(owner, title, prepared);
			} finally {
				prepared.close();
			}
			if (committed) {
				onDone.run();
			}
		}, e -> Ui.message(owner, title, MainWindow.errorText(e)));
	}

	static JComponent wordGrid(List<String> words) {
		// Ordna i kolonnar, slik ein skriv dei på papir.
		int rows = (words.size() + 2) / 3;
		var grid = new JPanel(new GridLayout(rows, 3, 24, 6));
		var mono = new Font(Font.MONOSPACED, Font.BOLD, UIManager.getFont("Label.font").getSize() + 2);
		for (int row = 0; row < rows; row++) {
			for (int column = 0; column < 3; column++) {
				int i = column * rows + row;
				var label = Ui.label(i < words.size() ? "%2d  %s".formatted(i + 1, words.get(i)) : "");
				label.setFont(mono);
				grid.add(label);
			}
		}
		grid.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
		return grid;
	}

	private static boolean showWords(Window owner, String title, PreparedRecovery prepared) {
		var holder = new JDialog[1];
		boolean[] next = {false};
		var content = Ui.column(Ui.bold("Skriv desse 24 orda på papir", 3), wordGrid(prepared.words()), //
				Ui.text("Orda er den einaste vegen inn dersom du mistar alle godkjende maskiner. " //
						+ "Den som har både orda og USB-eininga, kan lesa alt. Ta ikkje bilete av dei, og legg dei ikkje saman med USB-eininga.", 50));
		var proceed = Ui.button("Eg har skrive dei ned", () -> {
			next[0] = true;
			holder[0].dispose();
		});
		var cancel = Ui.button("Avbryt", () -> holder[0].dispose());
		holder[0] = Ui.dialog(owner, title, content, () -> holder[0].dispose(), null, List.of(cancel, proceed));
		holder[0].setVisible(true);
		return next[0];
	}

	private static boolean confirmWords(Window owner, String title, PreparedRecovery prepared) {
		var holder = new JDialog[1];
		boolean[] committed = {false};
		var fields = new ArrayList<JTextField>();
		var form = new JPanel(new GridLayout(0, 2, 8, 8));
		for (int position : prepared.confirmPositions()) {
			var field = new JTextField(14);
			var label = Ui.label("Ord nummer " + position);
			label.setLabelFor(field);
			fields.add(field);
			form.add(label);
			form.add(field);
		}
		var status = Ui.label(" ");
		var ok = new JButton[1];
		var cancel = Ui.button("Avbryt", () -> holder[0].dispose());
		ok[0] = Ui.button("Fullfør", () -> {
			var words = fields.stream().map(f -> f.getText().strip().toLowerCase(Locale.ROOT)).toList();
			setBusy(true, ok[0], cancel, fields);
			status.setText("Arbeider. Ikkje dra ut USB-eininga.");
			Ui.background(() -> {
				prepared.commit(words);
				return null;
			}, done -> {
				committed[0] = true;
				holder[0].dispose();
			}, e -> {
				if (e instanceof TryggUsbException t && t.code() == TryggUsbException.Code.MOUNT_FAILED) {
					// Endringa er gjord. Brukaren må ikkje tru at orda er ugyldige og kasta dei.
					committed[0] = true;
					Ui.message(holder[0], title, "Endringa er lagra, og dei 24 orda gjeld. Ta vare på dei.\n\nDisken kunne ikkje visast no. " + e.getMessage());
					holder[0].dispose();
					return;
				}
				setBusy(false, ok[0], cancel, fields);
				boolean wrong = e instanceof TryggUsbException t && t.code() == TryggUsbException.Code.WRONG_WORDS;
				status.setText(wrong ? "Minst eitt ord er feil. Sjå på papiret og prøv att." : " ");
				if (!wrong) {
					Ui.message(holder[0], title, MainWindow.errorText(e));
				}
			});
		});
		var content = Ui.column(Ui.bold("Kontroller det du skreiv", 3), Ui.text("Skriv inn desse fire orda frå papiret.", 40), form, status);
		holder[0] = Ui.dialog(owner, title, content, () -> {
			// Under skriving må dialogen stå til arbeidet er ferdig.
			if (cancel.isEnabled()) {
				holder[0].dispose();
			}
		}, ok[0], List.of(cancel, ok[0]));
		holder[0].setVisible(true);
		return committed[0];
	}

	private static void setBusy(boolean busy, JButton ok, JButton cancel, List<JTextField> fields) {
		ok.setEnabled(!busy);
		cancel.setEnabled(!busy);
		fields.forEach(f -> f.setEnabled(!busy));
	}
}
