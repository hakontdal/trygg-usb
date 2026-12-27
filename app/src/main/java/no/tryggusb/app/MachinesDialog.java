// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.DriveStatus;
import no.tryggusb.core.MachineInfo;

import javax.swing.*;
import java.awt.*;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Viser kven som kan opna eininga, og lèt brukaren fjerna maskiner. */
final class MachinesDialog {

	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d.M.yyyy").withZone(ZoneId.systemDefault());

	private MachinesDialog() {
	}

	private record Loaded(List<MachineInfo> machines, List<String> words) {
	}

	static void show(Window owner, Backend backend, DriveStatus drive) {
		String id = drive.volume().id();
		Ui.background(() -> new Loaded(backend.machines(id), backend.keyWords(id)), //
				loaded -> show(owner, backend, drive, loaded), //
				e -> Ui.message(owner, "Maskiner", MainWindow.errorText(e)));
	}

	private static void show(Window owner, Backend backend, DriveStatus drive, Loaded loaded) {
		var holder = new JDialog[1];
		var rows = new JPanel(new GridBagLayout());
		var c = new GridBagConstraints();
		c.insets = new Insets(4, 0, 4, 12);
		c.anchor = GridBagConstraints.WEST;
		c.gridy = 0;
		for (var machine : loaded.machines()) {
			c.gridx = 0;
			c.weightx = 1;
			rows.add(Ui.label(line(machine)), c);
			c.gridx = 1;
			c.weightx = 0;
			if (!machine.recovery() && !machine.thisMachine()) {
				rows.add(Ui.button("Fjern …", () -> {
					holder[0].dispose();
					remove(owner, backend, drive, machine);
				}), c);
			}
			c.gridy++; // utan dette hamnar «Fjern» på rada til feil maskin
		}
		var newWords = Ui.button("Nye gjenopprettingsord …", () -> {
			holder[0].dispose();
			newRecovery(owner, backend, drive);
		});
		var close = Ui.button("Lukk", () -> holder[0].dispose());
		var content = Ui.column(Ui.bold("Desse kan opna «" + drive.volume().label() + "»", 2), rows, //
				Ui.text("Kontrollord: " + String.join("  ", loaded.words()) + "\nAlle godkjende maskiner skal visa dei same seks orda.", 50));
		holder[0] = Ui.dialog(owner, "Maskiner", content, () -> holder[0].dispose(), close, List.of(newWords, close));
		holder[0].setVisible(true);
	}

	static String line(MachineInfo machine) {
		if (machine.recovery()) {
			return "Gjenopprettingsorda på papir";
		}
		String platform = switch (machine.platform() == null ? "" : machine.platform()) {
			case "macos" -> "Mac";
			case "windows" -> "Windows";
			default -> "ukjend type";
		};
		return machine.name() + " (" + platform + ", lagt til " + DATE.format(machine.addedAt()) + ")" + (machine.thisMachine() ? " – denne maskina" : "");
	}

	static JComponent plainList(List<MachineInfo> machines) {
		var panel = new JPanel(new GridLayout(0, 1, 0, 6));
		machines.forEach(m -> panel.add(Ui.label("•  " + line(m))));
		return panel;
	}

	private static void remove(Window owner, Backend backend, DriveStatus drive, MachineInfo machine) {
		var content = Ui.column(Ui.bold("Fjerna «" + machine.name() + "»?", 1), //
				Ui.text("USB-eininga blir låst, og alle filene blir krypterte på nytt. Det kan ta lang tid. Ikkje dra ut USB-eininga.\n\n" //
						+ "Filer som maskina alt har kopiert, kan du ikkje ta tilbake.", 44));
		if (!Ui.confirm(owner, "Fjern maskin", content, "Fjern", "Avbryt")) {
			return;
		}
		String id = drive.volume().id();
		Ui.background(() -> {
			backend.removeMachine(id, machine.kid());
			return backend.keyWords(id);
		}, words -> showNewWords(owner, words), e -> Ui.message(owner, "Fjern maskin", MainWindow.errorText(e)));
	}

	private static void newRecovery(Window owner, Backend backend, DriveStatus drive) {
		var content = Ui.text("Dei gamle orda sluttar å verka. USB-eininga blir låst, og alle filene blir krypterte på nytt. Det kan ta lang tid.", 44);
		if (!Ui.confirm(owner, "Nye gjenopprettingsord", content, "Hald fram", "Avbryt")) {
			return;
		}
		String id = drive.volume().id();
		RecoveryDialog.show(owner, "Nye gjenopprettingsord", () -> backend.prepareNewRecovery(id), //
				() -> Ui.background(() -> backend.keyWords(id), words -> showNewWords(owner, words), e -> Ui.message(owner, "Nye gjenopprettingsord", MainWindow.errorText(e))));
	}

	private static void showNewWords(Window owner, List<String> words) {
		Ui.message(owner, "Nøkkelen er bytt", "Neste gong ei anna maskin opnar USB-eininga, spør ho om bytet. Ho skal då visa desse seks orda:\n\n" + String.join("  ", words));
	}
}
