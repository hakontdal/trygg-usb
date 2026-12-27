// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.PlatformExtras;
import no.tryggusb.core.platform.UsbVolume;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.desktop.SystemSleepEvent;
import java.awt.desktop.SystemSleepListener;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Dvale, trygg utløysing og start ved innlogging på Mac. */
final class MacExtras implements PlatformExtras {

	private static final System.Logger LOG = System.getLogger(MacExtras.class.getName());
	private static final int EJECT_ATTEMPTS = 4;
	private static final String LABEL = "no.tryggusb.app";

	private final Path launchAgent;
	private final Optional<Path> program;
	private final Commands commands;
	private final long retryMillis;

	MacExtras() {
		this(Path.of(System.getProperty("user.home"), "Library", "LaunchAgents", LABEL + ".plist"), //
				MacPlatform.appContents().map(contents -> contents.resolve("MacOS/TryggUSB")), Commands.system(60), 1000);
		refreshAutostart();
	}

	MacExtras(Path launchAgent, Optional<Path> program, Commands commands, long retryMillis) {
		this.launchAgent = launchAgent;
		this.program = program;
		this.commands = commands;
		this.retryMillis = retryMillis;
	}

	/** Rettar fila når appen er flytta, eller når ho er skriven av ein eldre versjon. */
	void refreshAutostart() {
		if (autostartSupported() && autostartEnabled()) {
			try {
				if (!Files.readString(launchAgent).equals(agentPlist(program.get()))) {
					setAutostart(true);
				}
			} catch (IOException e) {
				LOG.log(System.Logger.Level.WARNING, "Fekk ikkje oppdatert start ved innlogging");
			}
		}
	}

	@Override
	public void onSuspend(Runnable lockAll) {
		if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.APP_EVENT_SYSTEM_SLEEP)) {
			return;
		}
		Desktop.getDesktop().addAppEventListener(new SystemSleepListener() {
			@Override
			public void systemAboutToSleep(SystemSleepEvent event) {
				lockAll.run();
			}

			@Override
			public void systemAwoke(SystemSleepEvent event) {
				// Eininga er framleis låst. macOS monterer henne ofte på nytt, og då blir ho opna automatisk.
			}
		});
	}

	@Override
	public boolean canEject(UsbVolume volume) {
		return volume.id().matches("disk\\d+(s\\d+)*");
	}

	@Override
	public void eject(UsbVolume volume) throws IOException {
		if (!canEject(volume)) {
			throw new IOException("Ukjend disk-ID");
		}
		// Spotlight og Finder kan halda på eininga ei kort stund etter at ho er låst.
		for (int attempt = 1; ; attempt++) {
			if (commands.run(null, List.of("/usr/sbin/diskutil", "eject", volume.id())).exitCode() == 0) {
				return;
			}
			if (attempt == EJECT_ATTEMPTS) {
				throw new IOException("USB-eininga er i bruk og kan ikkje løysast ut no");
			}
			try {
				Thread.sleep(retryMillis);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Avbrote", e);
			}
		}
	}

	@Override
	public boolean autostartSupported() {
		return program.isPresent();
	}

	@Override
	public boolean autostartEnabled() {
		return Files.exists(launchAgent);
	}

	@Override
	public void setAutostart(boolean on) throws IOException {
		if (!on) {
			Files.deleteIfExists(launchAgent);
			return;
		}
		Path executable = program.orElseThrow(() -> new IOException("Start ved innlogging krev at TryggUSB er installert som app"));
		Files.createDirectories(launchAgent.getParent());
		// Blir lese av macOS ved neste innlogging.
		Files.writeString(launchAgent, agentPlist(executable));
	}

	/** Startar programmet direkte. Går det gjennom /usr/bin/open, viser macOS «open» i lista over påloggingsobjekt. */
	private static String agentPlist(Path executable) {
		return """
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
				<plist version="1.0">
				<dict>
					<key>Label</key>
					<string>%s</string>
					<key>AssociatedBundleIdentifiers</key>
					<string>%s</string>
					<key>LimitLoadToSessionType</key>
					<string>Aqua</string>
					<key>ProgramArguments</key>
					<array>
						<string>%s</string>
						<string>--bakgrunn</string>
					</array>
					<key>RunAtLoad</key>
					<true/>
				</dict>
				</plist>
				""".formatted(LABEL, LABEL, Plist.escape(executable.toString()));
	}
}
