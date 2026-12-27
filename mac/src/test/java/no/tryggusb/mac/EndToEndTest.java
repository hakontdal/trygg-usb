// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.DriveStatus;
import no.tryggusb.core.TryggUsb;
import no.tryggusb.core.platform.*;
import org.cryptomator.integrations.mount.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ekte kjerne og kryptering med heile Mac-laget. Berre brikka, diskutil og sjølve monteringa er falske:
 * «disken» er rota i det dekrypterte filsystemet.
 */
class EndToEndTest {

	@TempDir
	Path tmp;
	private final SoftwareHelper chip = new SoftwareHelper();
	private final LinkedBlockingQueue<DriveStatus> events = new LinkedBlockingQueue<>();

	private final class TestPlatform implements Platform {
		private final String state;
		private final Path volumes;
		private final MacVolumeMounter mounter = new MacVolumeMounter(MacVolumeMounter.Mode.WEBDAV, tmp.resolve("synleg"), Optional.empty(), new RootService(), new RootService());

		TestPlatform(String state, Path volumes) {
			this.state = state;
			this.volumes = volumes;
		}

		@Override
		public String id() {
			return "macos";
		}

		@Override
		public boolean isSupported() {
			return true;
		}

		@Override
		public String machineName() {
			return state;
		}

		@Override
		public Path stateDirectory() {
			return tmp.resolve(state);
		}

		@Override
		public MachineKeyProvider machineKeys() {
			return new HelperKeyProvider(Path.of("/bin/sh"), chip);
		}

		@Override
		public VolumeMounter mounter() {
			return mounter;
		}

		@Override
		public UsbWatcher usbWatcher() {
			return new DiskUtilUsbWatcher(volumes, (in, cmd) -> new Commands.Result(0, //
					DiskUtilUsbWatcherTest.plist("disk4s1", "USB", false, "Pinne", Path.of(cmd.getLast())), ""), 50);
		}
	}

	private static final class RootService implements MountService {
		@Override
		public String displayName() {
			return "test";
		}

		@Override
		public boolean isSupported() {
			return true;
		}

		@Override
		public Set<MountCapability> capabilities() {
			return Set.of();
		}

		@Override
		public MountBuilder forFileSystem(Path root) {
			return new MountBuilder() {
				@Override
				public MountBuilder setLoopbackPort(int port) {
					return this;
				}

				@Override
				public MountBuilder setVolumeId(String id) {
					return this;
				}

				@Override
				public MountBuilder setVolumeName(String name) {
					return this;
				}

				@Override
				public Mount mount() {
					return new Mount() {
						@Override
						public Mountpoint getMountpoint() {
							return Mountpoint.forPath(root);
						}

						@Override
						public void unmount() {
						}

						@Override
						public void unmountForced() {
						}
					};
				}
			};
		}
	}

	private DriveStatus await(DriveStatus.State state) throws InterruptedException {
		for (; ; ) {
			var status = events.poll(20, TimeUnit.SECONDS);
			assertNotNull(status, "Venta på " + state);
			if (status.state() == state) {
				return status;
			}
			assertNotEquals(DriveStatus.State.ERROR, status.state(), () -> String.valueOf(status.problem()));
		}
	}

	private TryggUsb start(String machine, Path volumes) {
		events.clear();
		var core = new TryggUsb(new TestPlatform(machine, volumes));
		core.start(new TryggUsb.Listener() {
			@Override
			public void driveChanged(DriveStatus status) {
				events.add(status);
			}

			@Override
			public void driveRemoved(DriveStatus status) {
				events.add(status);
			}
		});
		return core;
	}

	@Test
	void createUnplugReplugAndEnrollSecondMac() throws Exception {
		Path volumes = Files.createDirectory(tmp.resolve("Volumes"));
		Path usb = Files.createDirectory(volumes.resolve("Pinne"));
		List<String> words;
		try (var core = start("Mac 1", volumes)) {
			String id = await(DriveStatus.State.NOT_TRYGGUSB).volume().id();
			try (var prepared = core.prepareCreate(id)) {
				words = prepared.words();
				prepared.commit(prepared.confirmPositions().stream().map(p -> words.get(p - 1)).toList());
			}
			var open = await(DriveStatus.State.MOUNTED);
			Files.writeString(open.mountPoint().resolve("hemmeleg.txt"), "blåbærsyltetøy");

			// Dra ut og set inn att. Eininga skal opna seg sjølv.
			Path away = tmp.resolve("lomme");
			Files.move(usb, away);
			await(DriveStatus.State.LOCKED);
			Files.move(away, usb);
			var again = await(DriveStatus.State.MOUNTED);
			assertEquals("blåbærsyltetøy", Files.readString(again.mountPoint().resolve("hemmeleg.txt")));
		}

		try (var files = Files.walk(usb)) {
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				assertFalse(file.toString().contains("hemmeleg"), "Filnamnet må vera kryptert");
				assertFalse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8).contains("syltet"), "Innhaldet må vera kryptert");
			}
		}

		try (var core = start("Mac 2", volumes)) {
			String id = await(DriveStatus.State.UNKNOWN_MACHINE).volume().id();
			assertEquals(3, core.enroll(id, String.join(" ", words)).size());
			core.unlock(id, false, false);
			var open = await(DriveStatus.State.MOUNTED);
			assertEquals("blåbærsyltetøy", Files.readString(open.mountPoint().resolve("hemmeleg.txt")));
		}
	}
}
