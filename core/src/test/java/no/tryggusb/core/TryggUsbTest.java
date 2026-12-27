// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.DriveStatus.State;
import no.tryggusb.core.TryggUsbException.Code;
import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.testing.FakePlatform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Den felles automatikken, med liksommaskiner og liksommontering. */
@Timeout(60)
class TryggUsbTest {

	@TempDir
	Path temp;
	UsbVolume usb;
	Side a;
	Side b;

	static final class Side implements TryggUsb.Listener {
		final FakePlatform platform;
		final TryggUsb app;
		final BlockingQueue<DriveStatus> events = new LinkedBlockingQueue<>();

		Side(String name, Path home) {
			platform = new FakePlatform(name, home);
			app = new TryggUsb(platform);
			app.start(this);
		}

		@Override
		public void driveChanged(DriveStatus status) {
			events.add(status);
		}

		@Override
		public void driveRemoved(DriveStatus status) {
			events.add(new DriveStatus(status.volume(), null, null, false, null));
		}

		DriveStatus await(State state) throws InterruptedException {
			while (true) {
				var s = events.poll(20, TimeUnit.SECONDS);
				assertNotNull(s, "fekk aldri tilstanden " + state);
				if (s.state() == state) {
					return s;
				}
			}
		}
	}

	@BeforeEach
	void setUp() throws Exception {
		usb = new UsbVolume("usb-1", Files.createDirectory(temp.resolve("usb")), "MINNE");
		a = new Side("Maskin A", temp.resolve("a"));
		b = new Side("Maskin B", temp.resolve("b"));
	}

	@AfterEach
	void tearDown() {
		a.app.close();
		b.app.close();
	}

	private static List<String> pick(PreparedRecovery p) {
		var out = new ArrayList<String>();
		for (int pos : p.confirmPositions()) {
			out.add(p.words().get(pos - 1));
		}
		return out;
	}

	private String create() throws Exception {
		a.platform.plugIn(usb);
		a.await(State.NOT_TRYGGUSB);
		try (var prepared = a.app.prepareCreate("usb-1")) {
			assertEquals(24, prepared.words().size());
			assertEquals(4, prepared.confirmPositions().size());
			var words = String.join(" ", prepared.words());
			var e = assertThrows(TryggUsbException.class, () -> prepared.commit(List.of("a", "b", "c", "d")));
			assertEquals(Code.WRONG_WORDS, e.code());
			assertFalse(Files.exists(usb.root().resolve("TryggUSB")));
			prepared.commit(pick(prepared));
			a.await(State.MOUNTED);
			return words;
		}
	}

	@Test
	void heileLivsløpet() throws Exception {
		var words = create();
		assertEquals("TryggUSB MINNE", a.platform.lastMount.volumeName());
		Files.writeString(a.platform.lastMount.root().resolve("x"), "hei");

		// filer i bruk
		a.platform.filesInUse = true;
		assertEquals(Code.IN_USE, assertThrows(TryggUsbException.class, () -> a.app.lock("usb-1", false)).code());
		assertEquals(State.MOUNTED, a.app.drives().getFirst().state());
		a.platform.filesInUse = false;
		// Finder held disken litt til: låsinga prøver sjølv på nytt
		a.platform.busyUnmounts.set(2);
		a.app.lock("usb-1", false);
		assertEquals(0, a.platform.busyUnmounts.get());
		a.await(State.LOCKED);
		assertFalse(a.platform.lastMount.root().getFileSystem().isOpen());

		// ut og inn att: opnar seg sjølv
		a.platform.pullOut(usb);
		a.await(null);
		a.platform.plugIn(usb);
		var status = a.await(State.MOUNTED);
		assertEquals("hei", Files.readString(status.mountPoint().resolve("x")));
		a.platform.pullOut(usb);
		a.await(null);
		assertFalse(a.platform.lastMount.root().getFileSystem().isOpen());

		// ny maskin
		b.platform.plugIn(usb);
		b.await(State.UNKNOWN_MACHINE);
		assertEquals(3, b.app.enroll("usb-1", words).size());
		b.app.unlock("usb-1", false, false);
		b.await(State.MOUNTED);
		b.platform.pullOut(usb);
		b.await(null);

		// A fjernar B medan eininga er open
		a.platform.plugIn(usb);
		a.await(State.MOUNTED);
		var kidB = a.app.machines("usb-1").stream().filter(m -> m.name().equals("Maskin B")).findFirst().orElseThrow().kid();
		a.app.removeMachine("usb-1", kidB);
		a.await(State.BUSY);
		a.await(State.MOUNTED);
		assertEquals("hei", Files.readString(a.platform.lastMount.root().resolve("x")));
		a.platform.pullOut(usb);
		a.await(null);
		b.platform.plugIn(usb);
		b.await(State.UNKNOWN_MACHINE);
	}

	@Test
	void nøkkelbyteSpørPåDenAndreMaskina() throws Exception {
		var words = create();
		a.app.lock("usb-1", false);
		b.platform.plugIn(usb);
		b.await(State.UNKNOWN_MACHINE);
		b.app.enroll("usb-1", words);
		try (var fresh = a.app.prepareNewRecovery("usb-1")) {
			fresh.commit(pick(fresh));
		}
		assertThrows(TryggUsbException.class, () -> b.app.unlock("usb-1", false, false));
		var status = b.await(State.NEEDS_ANSWER);
		assertEquals(Code.KEY_CHANGED, status.problem().code());
		assertEquals(a.app.keyWords("usb-1"), status.problem().change().keyWords());
		b.app.unlock("usb-1", false, true);
		b.await(State.MOUNTED);
	}

	@Test
	void monteringSomFeilarLetIkkjeEiningaStåOpen() throws Exception {
		create();
		a.app.lock("usb-1", false);
		a.platform.mountFails = true;
		assertEquals(Code.MOUNT_FAILED, assertThrows(TryggUsbException.class, () -> a.app.unlock("usb-1", false, false)).code());
		a.await(State.ERROR);
		a.platform.mountFails = false;
		a.app.unlock("usb-1", false, false);
		a.await(State.MOUNTED);
	}

	@Test
	void dvaleLåserAltSjølvMedOpneFiler() throws Exception {
		create();
		a.platform.filesInUse = true;
		a.app.lockAll();
		assertEquals(State.LOCKED, a.app.drives().getFirst().state());
		assertFalse(a.platform.lastMount.root().getFileSystem().isOpen());
	}
}
