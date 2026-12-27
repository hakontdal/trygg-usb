// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.DriveStatus;
import no.tryggusb.core.TryggUsb;
import no.tryggusb.core.TryggUsbException;
import no.tryggusb.core.platform.PlatformExtras;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Hovudvindauget: eitt kort per USB-eining. */
final class MainWindow extends JFrame implements TryggUsb.Listener {

	private final Backend backend;
	private final Optional<PlatformExtras> extras;
	private final Runnable onChange;
	private final JPanel cards = new JPanel();
	// Berre brukt på vindaugstråden
	private final Map<String, DriveStatus> drives = new LinkedHashMap<>();
	private final Map<String, long[]> progress = new HashMap<>();
	private final Map<String, JProgressBar> bars = new HashMap<>();
	private List<String> warnings = List.of();

	MainWindow(Backend backend, Optional<PlatformExtras> extras, Runnable onChange) {
		super("TryggUSB");
		this.backend = backend;
		this.extras = extras;
		this.onChange = onChange;
		setIconImages(List.of(Ui.icon(16, new Color(0x1F6F54), false), Ui.icon(32, new Color(0x1F6F54), false), Ui.icon(128, new Color(0x1F6F54), false)));

		cards.setLayout(new BoxLayout(cards, BoxLayout.Y_AXIS));
		cards.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
		var top = new JPanel(new BorderLayout());
		top.add(cards, BorderLayout.NORTH);
		var scroll = new JScrollPane(top, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		scroll.setBorder(null);
		scroll.getVerticalScrollBar().setUnitIncrement(16);
		add(scroll, BorderLayout.CENTER);
		add(footer(), BorderLayout.SOUTH);
		setSize(560, 420);
		setMinimumSize(new Dimension(460, 300));
		setLocationRelativeTo(null);
		rebuild();
	}

	private JComponent footer() {
		var footer = new JPanel(new BorderLayout());
		footer.setBorder(BorderFactory.createEmptyBorder(8, 16, 12, 16));
		footer.add(Ui.label("Testversjon. Bruk berre testdata."), BorderLayout.WEST);
		extras.filter(PlatformExtras::autostartSupported).ifPresent(e -> {
			var box = new JCheckBox("Start ved innlogging", e.autostartEnabled());
			box.addActionListener(event -> {
				try {
					e.setAutostart(box.isSelected());
				} catch (IOException ex) {
					box.setSelected(!box.isSelected());
					Ui.message(this, "TryggUSB", "Fekk ikkje endra innstillinga for start ved innlogging.");
				}
			});
			footer.add(box, BorderLayout.EAST);
		});
		return footer;
	}

	// ---- frå kjernen, på bakgrunnstrådar ----

	@Override
	public void driveChanged(DriveStatus status) {
		SwingUtilities.invokeLater(() -> {
			var before = drives.put(status.volume().id(), status);
			if (status.state() != DriveStatus.State.BUSY) {
				progress.remove(status.volume().id());
			}
			rebuild();
			boolean isNew = before == null || before.state() != status.state();
			if (isNew && status.state() == DriveStatus.State.NEEDS_ANSWER) {
				showWindow();
			}
		});
	}

	@Override
	public void driveRemoved(DriveStatus status) {
		SwingUtilities.invokeLater(() -> {
			drives.remove(status.volume().id());
			progress.remove(status.volume().id());
			rebuild();
		});
	}

	@Override
	public void progress(DriveStatus status, long done, long total) {
		SwingUtilities.invokeLater(() -> {
			progress.put(status.volume().id(), new long[]{done, total});
			var bar = bars.get(status.volume().id());
			if (bar != null) {
				update(bar, done, total);
			}
		});
	}

	// ---- vising ----

	/** Det som må ordnast før TryggUSB kan verka på denne maskina. Skal kallast på vindaugstråden. */
	void setWarnings(List<String> warnings) {
		this.warnings = List.copyOf(warnings);
		rebuild();
		if (!warnings.isEmpty()) {
			showWindow();
		}
	}

	List<DriveStatus> drives() {
		return List.copyOf(drives.values());
	}

	void showWindow() {
		setVisible(true);
		setExtendedState(getExtendedState() & ~Frame.ICONIFIED);
		if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) {
			Desktop.getDesktop().requestForeground(true);
		}
		toFront();
	}

	private void rebuild() {
		cards.removeAll();
		bars.clear();
		if (!warnings.isEmpty()) {
			var parts = new ArrayList<Component>();
			parts.add(Ui.bold("Noko manglar på denne maskina", 2));
			warnings.forEach(w -> parts.add(Ui.text(w, 40)));
			cards.add(framed(Ui.column(parts.toArray(Component[]::new)), new Color(0xD9822B)));
			cards.add(Box.createVerticalStrut(Ui.GAP));
		}
		if (drives.isEmpty()) {
			var empty = Ui.column(Ui.bold("Kopla til ei USB-eining", 4), //
					Ui.text("Godkjende USB-einingar blir opna av seg sjølve. Nye USB-einingar kan du ta i bruk her.", 40));
			empty.setBorder(BorderFactory.createEmptyBorder(40, 8, 8, 8));
			cards.add(empty);
		}
		drives.values().forEach(status -> {
			cards.add(card(status));
			cards.add(Box.createVerticalStrut(Ui.GAP));
		});
		cards.revalidate();
		cards.repaint();
		onChange.run();
	}

	private JComponent card(DriveStatus status) {
		String id = status.volume().id();
		var parts = new ArrayList<Component>();
		parts.add(Ui.bold(status.volume().label(), 2));
		parts.add(Ui.text(describe(status), 40));
		if (status.state() == DriveStatus.State.BUSY) {
			var bar = new JProgressBar();
			long[] p = progress.get(id);
			update(bar, p == null ? 0 : p[0], p == null ? 0 : p[1]);
			bars.put(id, bar);
			parts.add(bar);
		}
		var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
		buttons.setOpaque(false);
		actions(status).forEach(buttons::add);
		if (buttons.getComponentCount() > 0) {
			parts.add(buttons);
		}
		var card = Ui.column(parts.toArray(Component[]::new));
		Color line = UIManager.getColor("Separator.foreground");
		return framed(card, line == null ? Color.GRAY : line);
	}

	private static JComponent framed(JComponent content, Color line) {
		content.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(line, 1, true), //
				BorderFactory.createEmptyBorder(14, 14, 2, 14)));
		return content;
	}

	private static void update(JProgressBar bar, long done, long total) {
		bar.setIndeterminate(total <= 0);
		if (total > 0) {
			bar.setMaximum(1000);
			bar.setValue((int) (1000 * done / total));
			bar.setStringPainted(true);
			bar.setString(done + " av " + total + " filer");
		}
	}

	static String describe(DriveStatus status) {
		return switch (status.state()) {
			case NOT_TRYGGUSB -> "Vanleg USB-eining utan kryptering.";
			case UNKNOWN_MACHINE -> "Kryptert, men denne maskina er ikkje godkjend.";
			case LOCKED -> "Låst.";
			case BUSY -> "Arbeider. Ikkje dra ut USB-eininga.";
			case MOUNTED -> (status.readOnly() ? "Open, berre for lesing: " : "Open: ") + status.mountPoint();
			case NEEDS_ANSWER, ERROR -> status.problem() == null ? "Noko gjekk gale." : status.problem().getMessage();
		};
	}

	private List<JButton> actions(DriveStatus status) {
		String id = status.volume().id();
		var buttons = new ArrayList<JButton>();
		switch (status.state()) {
			case NOT_TRYGGUSB -> buttons.add(Ui.button("Ta i bruk TryggUSB …", () -> create(status)));
			case UNKNOWN_MACHINE -> buttons.add(Ui.button("Legg til denne maskina …", () -> EnrollDialog.show(this, backend, status)));
			case LOCKED -> {
				buttons.add(Ui.button("Lås opp", () -> run(() -> backend.unlock(id, false, false))));
				buttons.add(Ui.button("Maskiner …", () -> MachinesDialog.show(this, backend, status)));
			}
			case MOUNTED -> {
				buttons.add(Ui.button("Vis filene", () -> openFolder(status)));
				buttons.add(Ui.button("Lås", () -> lock(status)));
				buttons.add(Ui.button("Maskiner …", () -> MachinesDialog.show(this, backend, status)));
			}
			case NEEDS_ANSWER -> buttons.add(Ui.button("Svar …", () -> answer(status)));
			case ERROR -> buttons.add(Ui.button("Prøv att", () -> run(() -> backend.unlock(id, false, false))));
			case BUSY -> {
			}
		}
		if (status.state() != DriveStatus.State.BUSY && extras.isPresent() && extras.get().canEject(status.volume())) {
			boolean open = status.state() == DriveStatus.State.MOUNTED;
			buttons.add(Ui.button(open ? "Lås og løys ut" : "Løys ut", () -> run(() -> backend.eject(id))));
		}
		return buttons;
	}

	// ---- handlingar ----

	private interface Action {
		void run() throws TryggUsbException;
	}

	private void run(Action action) {
		Ui.background(() -> {
			action.run();
			return null;
		}, done -> {
		}, this::showError);
	}

	private void showError(Exception e) {
		// Ventar på svar frå brukaren: kortet viser alt spørsmålet.
		if (e instanceof TryggUsbException t && (t.code() == TryggUsbException.Code.OLDER || t.code() == TryggUsbException.Code.KEY_CHANGED)) {
			return;
		}
		Ui.message(this, "TryggUSB", errorText(e));
	}

	static String errorText(Exception e) {
		// Andre feil kan innehalda filnamn frå kvelven. Dei blir ikkje viste.
		return e instanceof TryggUsbException ? e.getMessage() : "Noko uventa gjekk gale. Prøv att.";
	}

	private void create(DriveStatus status) {
		var content = Ui.column(Ui.bold("Ta i bruk TryggUSB på «" + status.volume().label() + "»?", 1), //
				Ui.text("USB-eininga får eit kryptert område. Denne maskina blir godkjend.\n\n" //
						+ "Filene som ligg der frå før, blir ikkje sletta og ikkje krypterte.\n\n" //
						+ "I neste steg får du 24 ord. Ha papir og penn klart.", 42));
		if (Ui.confirm(this, "Ny USB-eining", content, "Hald fram", "Avbryt")) {
			RecoveryDialog.show(this, "Ny USB-eining", () -> backend.prepareCreate(status.volume().id()), () -> {
			});
		}
	}

	private void lock(DriveStatus status) {
		String id = status.volume().id();
		Ui.background(() -> {
			backend.lock(id, false);
			return null;
		}, done -> {
		}, e -> {
			if (e instanceof TryggUsbException t && t.code() == TryggUsbException.Code.IN_USE) {
				var content = Ui.text("Eit program brukar filer på USB-eininga. Lukk filene og prøv att.\n\n" //
						+ "Tvingar du låsing, kan endringar som ikkje er lagra, gå tapt.", 40);
				if (Ui.confirm(this, "USB-eininga er i bruk", content, "Tving låsing", "Avbryt")) {
					run(() -> backend.lock(id, true));
				}
			} else {
				showError(e);
			}
		});
	}

	private void answer(DriveStatus status) {
		String id = status.volume().id();
		var problem = status.problem();
		if (problem != null && problem.code() == TryggUsbException.Code.OLDER) {
			var content = Ui.text("Tilgangsfila på USB-eininga er eldre enn sist ho vart brukt her. " //
					+ "Det kan skje etter gjenoppretting frå reservekopi, men òg om nokon har tukla med USB-eininga.\n\n" //
					+ "Du kan opna henne berre for lesing.", 42);
			if (Ui.confirm(this, "Eldre tilgangsfil", content, "Opne for lesing", "Nei")) {
				run(() -> backend.unlock(id, true, false));
			}
		} else if (problem != null && problem.code() == TryggUsbException.Code.KEY_CHANGED && problem.change() != null) {
			var content = Ui.column(Ui.text("Hovudnøkkelen på denne USB-eininga er bytt. Har du fjerna ei maskin eller laga ny gjenopprettingsnøkkel?", 46), //
					Ui.bold("Desse kan opna USB-eininga:", 0), MachinesDialog.plainList(problem.change().machines()), //
					Ui.bold("Maskina som gjorde bytet, skal visa dei same orda:", 0), //
					Ui.text(String.join("  ", problem.change().keyWords()), 46), //
					Ui.text("Svar nei dersom du er usikker. Då blir ingenting opna eller endra.", 46));
			if (Ui.confirm(this, "Nøkkelen er bytt", content, "Ja, det var eg", "Nei")) {
				run(() -> backend.unlock(id, false, true));
			}
		}
	}

	private void openFolder(DriveStatus status) {
		Ui.background(() -> {
			Desktop.getDesktop().open(status.mountPoint().toFile());
			return null;
		}, done -> {
		}, e -> Ui.message(this, "TryggUSB", "Fekk ikkje opna mappa. Du finn henne her:\n" + status.mountPoint()));
	}
}
