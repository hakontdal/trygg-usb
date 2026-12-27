// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.*;
import no.tryggusb.core.platform.UsbVolume;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Vindauget med oppdikta einingar, utan kjerne og USB. Kan startast frå utviklarverktøyet. */
public final class Demo {

	static final List<String> WORDS = List.of(("meny kumlokk vegskilt badstove venskap oppmøte snork nybygg palett målar hummar kinn "
			+ "esel djup antenne menneske biceps drosje bjølle teikning bilveg lovtekst duskregn lokal").split(" "));
	static final List<MachineInfo> MACHINES = List.of(
			new MachineInfo("m.1", false, "Mac mini", "macos", Instant.parse("2026-12-27T12:00:00Z"), true),
			new MachineInfo("m.2", false, "<html><b>Lur PC", "windows", Instant.parse("2026-12-27T12:00:00Z"), false),
			new MachineInfo("r.1", true, "Gjenoppretting", null, Instant.parse("2026-12-27T12:00:00Z"), false));

	private Demo() {
	}

	static DriveStatus drive(String id, String label, DriveStatus.State state, TryggUsbException problem) {
		return new DriveStatus(new UsbVolume(id, Path.of("/Volumes", id), label), state, state == DriveStatus.State.MOUNTED ? Path.of("/Volumes/TryggUSB") : null, false, problem);
	}

	static final class FakeBackend implements Backend {
		@Override
		public void unlock(String id, boolean older, boolean change) {
		}

		@Override
		public void lock(String id, boolean force) throws TryggUsbException {
			if (!force) {
				throw new TryggUsbException(TryggUsbException.Code.IN_USE, "I bruk");
			}
		}

		@Override
		public void eject(String id) {
		}

		@Override
		public PreparedRecovery prepareCreate(String id) {
			return new PreparedRecovery() {
				@Override
				public List<String> words() {
					return WORDS;
				}

				@Override
				public List<Integer> confirmPositions() {
					return List.of(3, 8, 15, 22);
				}

				@Override
				public void commit(List<String> words) throws TryggUsbException {
					if (!words.equals(confirmPositions().stream().map(p -> WORDS.get(p - 1)).toList())) {
						throw new TryggUsbException(TryggUsbException.Code.WRONG_WORDS, "Feil ord");
					}
				}

				@Override
				public void close() {
				}
			};
		}

		@Override
		public PreparedRecovery prepareNewRecovery(String id) {
			return prepareCreate(id);
		}

		@Override
		public List<MachineInfo> enroll(String id, String words) {
			return MACHINES;
		}

		@Override
		public List<MachineInfo> machines(String id) {
			return MACHINES;
		}

		@Override
		public List<String> keyWords(String id) {
			return List.of("pyramide", "evidens", "kvinne", "snikkar", "fosfor", "tragedie");
		}

		@Override
		public void removeMachine(String id, String kid) {
		}

		@Override
		public void close() {
		}
	}

	static MainWindow window() {
		var window = new MainWindow(new FakeBackend(), Optional.empty(), () -> {
		});
		window.driveChanged(drive("disk4s1", "Kingston 64", DriveStatus.State.MOUNTED, null));
		window.driveChanged(drive("disk5s1", "<html><h1>Falsk", DriveStatus.State.NOT_TRYGGUSB, null));
		window.driveChanged(drive("disk6s1", "Arkiv", DriveStatus.State.BUSY, null));
		window.progress(drive("disk6s1", "Arkiv", DriveStatus.State.BUSY, null), 30, 120);
		window.driveChanged(drive("disk7s1", "Ny her", DriveStatus.State.UNKNOWN_MACHINE, null));
		return window;
	}

	public static void main(String[] args) {
		SwingUtilities.invokeLater(() -> {
			var window = window();
			window.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
			window.setSize(new Dimension(600, 640));
			window.setVisible(true);
		});
	}
}
