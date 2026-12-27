// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.TryggUsb;
import no.tryggusb.core.platform.Platform;

import javax.swing.*;
import java.awt.*;
import java.awt.desktop.AppReopenedListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;

/** Startar TryggUSB. Med {@code --bakgrunn} blir vindauget ikkje vist før brukaren ber om det. */
public final class Main {

	private Main() {
	}

	public static void main(String[] args) throws Exception {
		System.setProperty("apple.awt.application.name", "TryggUSB");
		System.setProperty("apple.awt.application.appearance", "system");
		System.setProperty("apple.awt.enableTemplateImages", "true");
		boolean background = Arrays.asList(args).contains("--bakgrunn");
		SwingUtilities.invokeAndWait(Main::setLookAndFeel);

		Platform platform = ServiceLoader.load(Platform.class).stream() //
				.map(ServiceLoader.Provider::get).filter(Platform::isSupported).findFirst().orElse(null);
		if (platform == null) {
			SwingUtilities.invokeAndWait(() -> Ui.message(null, "TryggUSB", "TryggUSB støttar ikkje dette operativsystemet."));
			System.exit(1);
		}
		SingleInstance instance;
		try {
			instance = SingleInstance.acquire(platform.stateDirectory());
		} catch (IOException e) {
			SwingUtilities.invokeAndWait(() -> Ui.message(null, "TryggUSB", "Fekk ikkje skrive til mappa " + platform.stateDirectory()));
			System.exit(1);
			return;
		}
		if (instance == null) {
			System.exit(0);
		}
		SwingUtilities.invokeLater(() -> start(platform, instance, background));
	}

	private static void setLookAndFeel() {
		try {
			UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
		} catch (ReflectiveOperationException | UnsupportedLookAndFeelException e) {
			// Standardutsjånaden verkar òg.
		}
	}

	private static void start(Platform platform, SingleInstance instance, boolean background) {
		var core = new TryggUsb(platform);
		var backend = new CoreBackend(core);
		var tray = new Tray[1];
		var window = new MainWindow[1];
		window[0] = new MainWindow(backend, platform.extras(), () -> {
			if (tray[0] != null) {
				tray[0].update(window[0].drives());
			}
		});
		var quitting = new AtomicBoolean();
		Runnable quit = () -> {
			if (quitting.compareAndSet(false, true)) {
				window[0].setVisible(false);
				Ui.background(() -> {
					backend.close();
					instance.close();
					return null;
				}, done -> System.exit(0), e -> System.exit(1));
			}
		};
		tray[0] = Tray.install(window[0]::showWindow, quit);
		boolean hasTray = tray[0] != null;
		window[0].setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
		window[0].addWindowListener(new WindowAdapter() {
			@Override
			public void windowClosing(WindowEvent e) {
				if (hasTray) {
					window[0].setVisible(false);
				} else {
					window[0].setExtendedState(Frame.ICONIFIED);
				}
			}
		});
		instance.listen(() -> SwingUtilities.invokeLater(window[0]::showWindow));
		if (Desktop.isDesktopSupported()) {
			var desktop = Desktop.getDesktop();
			if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
				desktop.setQuitHandler((e, response) -> {
					response.cancelQuit(); // Me avsluttar sjølve når alt er låst.
					quit.run();
				});
			}
			if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
				desktop.addAppEventListener((AppReopenedListener) e -> window[0].showWindow());
			}
		}
		// Avslutting utanom menyen, til dømes ved utlogging.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			if (quitting.compareAndSet(false, true)) {
				core.close();
			}
		}, "avslutt"));
		if (!background || !hasTray) {
			window[0].showWindow();
		}
		core.start(window[0]);
		Ui.background(() -> missing(platform), window[0]::setWarnings, e -> {
		});
	}

	/** Kan ta tid, fordi brikka og monteringa blir spurde. */
	static List<String> missing(Platform platform) {
		var reasons = new ArrayList<String>();
		if (!platform.machineKeys().isAvailable()) {
			reasons.add(platform.machineKeys().unavailableReason());
		}
		if (!platform.mounter().isAvailable()) {
			reasons.add(platform.mounter().unavailableReason());
		}
		return reasons;
	}
}
