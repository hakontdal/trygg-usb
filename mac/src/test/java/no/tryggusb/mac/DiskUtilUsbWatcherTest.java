// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DiskUtilUsbWatcherTest {

	@TempDir
	Path volumes;
	private final List<String> events = new ArrayList<>();
	private final UsbWatcher.Listener listener = new UsbWatcher.Listener() {
		@Override
		public void attached(UsbVolume volume) {
			events.add("+" + volume.id() + " " + volume.label());
		}

		@Override
		public void detached(UsbVolume volume) {
			events.add("-" + volume.id());
		}
	};

	static byte[] plist(String device, String bus, boolean internal, String name, Path mountPoint) {
		return ("""
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
				<plist version="1.0"><dict>
				<key>AESHardware</key><false/>
				<key>APFSPhysicalStores</key><array><dict><key>DeviceIdentifier</key><string>feil</string></dict></array>
				<key>BusProtocol</key><string>%s</string>
				<key>DeviceIdentifier</key><string>%s</string>
				<key>Internal</key><%s/>
				<key>MountPoint</key><string>%s</string>
				<key>VolumeName</key><string>%s</string>
				</dict></plist>""").formatted(bus, device, internal, Plist.escape(mountPoint.toString()), Plist.escape(name)).getBytes(StandardCharsets.UTF_8);
	}

	@Test
	void reportsUsbOnceAndDetachesIt() throws Exception {
		Path usb = Files.createDirectory(volumes.resolve("Pinne & Å"));
		var calls = new ArrayList<List<String>>();
		var watcher = new DiskUtilUsbWatcher(volumes, (in, cmd) -> {
			calls.add(cmd);
			return new Commands.Result(0, plist("disk4s1", "USB", false, "Pinne & Å", usb), "");
		}, 1000);
		watcher.poll(listener);
		watcher.poll(listener);
		assertEquals(List.of("+disk4s1 Pinne & Å"), events);
		assertEquals(1, calls.size(), "diskutil skal berre køyrast for nye volum");
		Files.delete(usb);
		watcher.poll(listener);
		assertEquals("-disk4s1", events.getLast());
	}

	@Test
	void ignoresInternalNetworkImagesAndPlainDirectories() throws Exception {
		Path path = Path.of("/Volumes/X");
		assertTrue(DiskUtilUsbWatcher.parse(path, plist("disk3s1", "Apple Fabric", true, "X", path)).isEmpty());
		assertTrue(DiskUtilUsbWatcher.parse(path, plist("disk5s1", "Disk Image", false, "X", path)).isEmpty());
		assertTrue(DiskUtilUsbWatcher.parse(path, plist("disk4s1", "USB", false, "X", Path.of("/"))).isEmpty());
		assertTrue(DiskUtilUsbWatcher.parse(path, plist("disk4s1", "USB", false, "X", path)).isPresent());
	}

	@Test
	void retriesWhenDiskutilIsNotReady() throws Exception {
		Path usb = Files.createDirectory(volumes.resolve("USB"));
		int[] calls = {0};
		var watcher = new DiskUtilUsbWatcher(volumes, (in, cmd) -> ++calls[0] < 3 //
				? new Commands.Result(1, new byte[0], "") //
				: new Commands.Result(0, plist("disk4s1", "USB", false, "USB", usb), ""), 1000);
		watcher.poll(listener);
		watcher.poll(listener);
		assertTrue(events.isEmpty());
		watcher.poll(listener);
		assertEquals(1, events.size());
	}

	@Test
	void unreadableVolumesDirectoryDoesNotDetachAnything() throws Exception {
		Path dir = Files.createDirectory(volumes.resolve("v"));
		Path usb = Files.createDirectory(dir.resolve("USB"));
		var watcher = new DiskUtilUsbWatcher(dir, (in, cmd) -> new Commands.Result(0, plist("disk4s1", "USB", false, "USB", usb), ""), 1000);
		watcher.poll(listener);
		Files.move(dir, volumes.resolve("flytta"));
		watcher.poll(listener);
		assertEquals(1, events.size());
	}
}
