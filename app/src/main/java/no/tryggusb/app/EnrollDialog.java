// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.DriveStatus;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/** Legg til denne maskina med dei 24 gjenopprettingsorda. */
final class EnrollDialog {

	private EnrollDialog() {
	}

	static void show(Window owner, Backend backend, DriveStatus drive) {
		var holder = new JDialog[1];
		var input = new JTextArea(4, 42);
		input.setLineWrap(true);
		input.setWrapStyleWord(true);
		input.setFont(new Font(Font.MONOSPACED, Font.PLAIN, UIManager.getFont("Label.font").getSize() + 1));
		input.getAccessibleContext().setAccessibleName("Dei 24 orda");
		var status = Ui.label(" ");
		var cancel = Ui.button("Avbryt", () -> holder[0].dispose());
		var ok = new JButton[1];
		ok[0] = Ui.button("Legg til", () -> {
			String words = input.getText();
			ok[0].setEnabled(false);
			cancel.setEnabled(false);
			status.setText("Arbeider. Ikkje dra ut USB-eininga.");
			Ui.background(() -> backend.enroll(drive.volume().id(), words), machines -> {
				input.setText("");
				holder[0].dispose();
				var list = Ui.column(Ui.bold("Denne maskina er godkjend", 2), Ui.text("Desse kan no opna USB-eininga. Kjenner du ikkje att ei maskin, bør du fjerna henne.", 44), //
						MachinesDialog.plainList(machines));
				var done = new JDialog[1];
				var close = Ui.button("Opne USB-eininga", () -> done[0].dispose());
				done[0] = Ui.dialog(owner, "Ny maskin", list, () -> done[0].dispose(), close, List.of(close));
				done[0].setVisible(true);
				Ui.background(() -> {
					backend.unlock(drive.volume().id(), false, false);
					return null;
				}, x -> {
				}, e -> Ui.message(owner, "Ny maskin", MainWindow.errorText(e)));
			}, e -> {
				ok[0].setEnabled(true);
				cancel.setEnabled(true);
				status.setText(" ");
				Ui.message(holder[0], "Ny maskin", MainWindow.errorText(e));
			});
		});
		var content = Ui.column(Ui.bold("Skriv inn dei 24 orda", 3), //
				Ui.text("Du fekk orda då USB-eininga vart teken i bruk. Skriv dei i rett rekkjefølgje med mellomrom mellom.", 44), //
				new JScrollPane(input), status);
		holder[0] = Ui.dialog(owner, "Ny maskin", content, () -> {
			if (cancel.isEnabled()) {
				holder[0].dispose();
			}
		}, ok[0], List.of(cancel, ok[0]));
		holder[0].setVisible(true);
	}
}
