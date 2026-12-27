// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.DriveStatus;

import java.awt.*;
import java.awt.image.BaseMultiResolutionImage;
import java.util.List;

/** Ikonet i menylinja på Mac og systemstatusfeltet på Windows. */
final class Tray {

	private final TrayIcon icon;
	private final boolean mac;

	private Tray(TrayIcon icon, boolean mac) {
		this.icon = icon;
		this.mac = mac;
	}

	/** @return {@code null} når systemet ikkje har plass til ikon. */
	static Tray install(Runnable show, Runnable quit) {
		if (!SystemTray.isSupported()) {
			return null;
		}
		boolean mac = System.getProperty("os.name", "").startsWith("Mac");
		var menu = new PopupMenu();
		var showItem = new MenuItem("Vis TryggUSB");
		showItem.addActionListener(e -> show.run());
		var quitItem = new MenuItem("Lås alt og avslutt");
		quitItem.addActionListener(e -> quit.run());
		menu.add(showItem);
		menu.addSeparator();
		menu.add(quitItem);
		var icon = new TrayIcon(image(mac, false), "TryggUSB", menu);
		icon.setImageAutoSize(!mac);
		icon.addActionListener(e -> show.run());
		try {
			SystemTray.getSystemTray().add(icon);
		} catch (AWTException e) {
			return null;
		}
		return new Tray(icon, mac);
	}

	private static Image image(boolean mac, boolean open) {
		Color color = mac ? Color.BLACK : new Color(open ? 0xD9822B : 0x2E9E78);
		return new BaseMultiResolutionImage(Ui.icon(16, color, open), Ui.icon(32, color, open), Ui.icon(64, color, open));
	}

	void update(List<DriveStatus> drives) {
		long open = drives.stream().filter(d -> d.state() == DriveStatus.State.MOUNTED).count();
		icon.setImage(image(mac, open > 0));
		icon.setToolTip(open == 0 ? "TryggUSB: ingen opne USB-einingar" : "TryggUSB: " + open + (open == 1 ? " open USB-eining" : " opne USB-einingar"));
	}
}
