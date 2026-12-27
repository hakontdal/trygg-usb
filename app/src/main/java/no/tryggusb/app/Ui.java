// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.function.Consumer;

/** Små byggjeklossar til vindauget. */
final class Ui {

	static final int GAP = 12;

	private Ui() {
	}

	/**
	 * Tekst som aldri blir tolka som HTML. Swing gjer elles det når teksten startar med {@code <html>},
	 * og namn på diskar og maskiner kjem frå USB-eininga.
	 */
	static JLabel label(String text) {
		var label = new JLabel();
		label.putClientProperty("html.disable", Boolean.TRUE);
		label.setText(text);
		return label;
	}

	static JLabel bold(String text, float extraSize) {
		var label = label(text);
		label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + extraSize));
		return label;
	}

	/** Tekst over fleire linjer, som kan markerast og kopierast. */
	static JTextArea text(String text, int columns) {
		var area = new JTextArea(text);
		area.setEditable(false);
		area.setLineWrap(true);
		area.setWrapStyleWord(true);
		area.setOpaque(false);
		area.setBorder(null);
		area.setFont(UIManager.getFont("Label.font"));
		area.setColumns(columns);
		// Utan breidd reknar JTextArea ut feil høgd.
		area.setSize(area.getPreferredSize().width, Short.MAX_VALUE);
		area.setRows(Math.max(1, area.getPreferredSize().height / area.getFontMetrics(area.getFont()).getHeight()));
		return area;
	}

	static JButton button(String text, Runnable action) {
		var button = new JButton(new AbstractAction(text) {
			@Override
			public void actionPerformed(ActionEvent e) {
				action.run();
			}
		});
		button.getAccessibleContext().setAccessibleName(text);
		return button;
	}

	static JPanel column(Component... children) {
		var panel = new JPanel(new GridBagLayout());
		panel.setOpaque(false);
		var c = new GridBagConstraints();
		c.gridx = 0;
		c.weightx = 1;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.anchor = GridBagConstraints.NORTHWEST;
		c.insets = new Insets(0, 0, GAP, 0);
		for (Component child : children) {
			panel.add(child, c);
		}
		return panel;
	}

	/** Ein dialog med innhald og knappar. Escape og lukkeknappen gjer det same som {@code onCancel}. */
	static JDialog dialog(Window owner, String title, JComponent content, Runnable onCancel, JButton defaultButton, List<JButton> buttons) {
		var dialog = new JDialog(owner, title, Dialog.ModalityType.DOCUMENT_MODAL);
		dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
		dialog.addWindowListener(new java.awt.event.WindowAdapter() {
			@Override
			public void windowClosing(java.awt.event.WindowEvent e) {
				onCancel.run();
			}
		});
		var row = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
		buttons.forEach(row::add);
		var root = new JPanel(new BorderLayout(0, GAP));
		root.setBorder(BorderFactory.createEmptyBorder(20, 20, 16, 20));
		root.add(content, BorderLayout.CENTER);
		root.add(row, BorderLayout.SOUTH);
		dialog.setContentPane(root);
		dialog.getRootPane().setDefaultButton(defaultButton);
		dialog.getRootPane().registerKeyboardAction(e -> onCancel.run(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
		dialog.pack();
		dialog.setMinimumSize(dialog.getSize());
		dialog.setLocationRelativeTo(owner);
		return dialog;
	}

	static void message(Window owner, String title, String message) {
		var holder = new JDialog[1];
		var ok = button("OK", () -> holder[0].dispose());
		holder[0] = dialog(owner, title, text(message, 38), () -> holder[0].dispose(), ok, List.of(ok));
		holder[0].setVisible(true);
	}

	/** Spør ja eller nei. «Nei» er standard, og lukking tyder nei. */
	static boolean confirm(Window owner, String title, JComponent content, String yes, String no) {
		var holder = new JDialog[1];
		boolean[] answer = {false};
		var yesButton = button(yes, () -> {
			answer[0] = true;
			holder[0].dispose();
		});
		var noButton = button(no, () -> holder[0].dispose());
		holder[0] = dialog(owner, title, content, () -> holder[0].dispose(), noButton, List.of(yesButton, noButton));
		SwingUtilities.invokeLater(noButton::requestFocusInWindow);
		holder[0].setVisible(true);
		return answer[0];
	}

	interface Work<T> {
		T run() throws Exception;
	}

	/** Køyrer arbeidet utanfor vindaugstråden, og svaret på vindaugstråden. */
	static <T> void background(Work<T> work, Consumer<T> onDone, Consumer<Exception> onError) {
		Thread.ofPlatform().daemon(false).name("arbeid").start(() -> {
			try {
				T result = work.run();
				SwingUtilities.invokeLater(() -> onDone.accept(result));
			} catch (Exception e) {
				SwingUtilities.invokeLater(() -> onError.accept(e));
			}
		});
	}

	/** Hengelås. På Mac blir han teikna svart, og macOS fargar han etter menylinja. */
	static BufferedImage icon(int size, Color color, boolean open) {
		var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
		var g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(color);
		double u = size / 16.0;
		g.setStroke(new BasicStroke((float) (1.8 * u)));
		double left = open ? 7.2 : 4.6;
		g.draw(new java.awt.geom.Path2D.Double() {{
			moveTo(left * u, 7.5 * u);
			lineTo(left * u, 5 * u);
			curveTo(left * u, 0.8 * u, (left + 6.8) * u, 0.8 * u, (left + 6.8) * u, 5 * u);
			lineTo((left + 6.8) * u, (open ? 5.6 : 7.5) * u);
		}});
		g.fill(new java.awt.geom.RoundRectangle2D.Double(2.5 * u, 7 * u, 11 * u, 7.6 * u, 2.5 * u, 2.5 * u));
		g.dispose();
		return image;
	}
}
