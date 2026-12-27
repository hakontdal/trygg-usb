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

	private static final String LABEL = "no.tryggusb.app";

	private final Path launchAgent;
	private final Optional<Path> app;
	private final Commands commands;

	MacExtras() {
		this(Path.of(System.getProperty("user.home"), "Library", "LaunchAgents", LABEL + ".plist"), //
				MacPlatform.appContents().map(Path::getParent), Commands.system(60));
	}

	MacExtras(Path launchAgent, Optional<Path> app, Commands commands) {
		this.launchAgent = launchAgent;
		this.app = app;
		this.commands = commands;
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
		var result = commands.run(null, List.of("/usr/sbin/diskutil", "eject", volume.id()));
		if (result.exitCode() != 0) {
			throw new IOException("Eininga er i bruk og kan ikkje løysast ut no");
		}
	}

	@Override
	public boolean autostartSupported() {
		return app.isPresent();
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
		Path bundle = app.orElseThrow(() -> new IOException("Start ved innlogging krev at TryggUSB er installert som app"));
		Files.createDirectories(launchAgent.getParent());
		// Blir lese av macOS ved neste innlogging.
		Files.writeString(launchAgent, """
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
				<plist version="1.0">
				<dict>
					<key>Label</key>
					<string>%s</string>
					<key>ProgramArguments</key>
					<array>
						<string>/usr/bin/open</string>
						<string>-g</string>
						<string>%s</string>
						<string>--args</string>
						<string>--bakgrunn</string>
					</array>
					<key>RunAtLoad</key>
					<true/>
				</dict>
				</plist>
				""".formatted(LABEL, Plist.escape(bundle.toString())));
	}
}
