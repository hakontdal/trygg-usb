// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import org.cryptomator.frontend.webdav.mount.FallbackMounter;
import org.cryptomator.integrations.mount.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MacVolumeMounterTest {

	@TempDir
	Path tmp;

	/** Falsk montering som hugsar kva som skjedde. */
	private static final class FakeService implements MountService {
		final List<String> log = new ArrayList<>();
		boolean failMount;
		boolean busy;
		Path systemPath;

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
			return EnumSet.allOf(MountCapability.class);
		}

		@Override
		public MountBuilder forFileSystem(Path root) {
			return new MountBuilder() {
				private Path mountPoint = systemPath;

				@Override
				public MountBuilder setMountpoint(Path path) {
					mountPoint = path;
					return this;
				}

				@Override
				public MountBuilder setVolumeName(String name) {
					log.add("name=" + name);
					return this;
				}

				@Override
				public MountBuilder setVolumeId(String id) {
					log.add("id=" + id.length());
					return this;
				}

				@Override
				public MountBuilder setLoopbackPort(int port) {
					return this;
				}

				@Override
				public MountBuilder setReadOnly(boolean readOnly) {
					return this;
				}

				@Override
				public Mount mount() throws MountFailedException {
					if (failMount) {
						throw new MountFailedException("tillegget er slått av");
					}
					return new Mount() {
						@Override
						public Mountpoint getMountpoint() {
							return Mountpoint.forPath(mountPoint);
						}

						@Override
						public void unmount() throws UnmountFailedException {
							if (busy) {
								throw new UnmountFailedException("busy");
							}
							log.add("unmount");
						}

						@Override
						public void unmountForced() {
							busy = false;
							log.add("forced");
						}

						@Override
						public void close() {
							log.add("close");
						}
					};
				}
			};
		}
	}

	private final FakeService fskit = new FakeService();
	private final FakeService webdav = new FakeService();

	private MacVolumeMounter mounter(MacVolumeMounter.Mode mode, Optional<String> type) {
		webdav.systemPath = Path.of("/Volumes/Test");
		return new MacVolumeMounter(mode, tmp.resolve("TryggUSB"), type, fskit, webdav);
	}

	private MountRequest request(String name) {
		return new MountRequest(tmp, name, "id", false);
	}

	@Test
	void fskitMountsInOwnDirectoryAndRemovesIt() throws Exception {
		var volume = mounter(MacVolumeMounter.Mode.AUTO, Optional.of("cryptomatorfs")).mount(request("Min pinne"));
		assertEquals(tmp.resolve("TryggUSB/Min pinne"), volume.mountPoint());
		assertTrue(Files.isDirectory(volume.mountPoint()));
		volume.unmount();
		assertFalse(Files.exists(volume.mountPoint()));
		assertEquals(List.of("name=Min pinne", "unmount", "close"), fskit.log);
		assertTrue(webdav.log.isEmpty());
	}

	@Test
	void fallsBackToWebDavOnlyInAutoMode() throws Exception {
		fskit.failMount = true;
		var volume = mounter(MacVolumeMounter.Mode.AUTO, Optional.of("cryptomatorfs")).mount(request("A"));
		assertEquals(Path.of("/Volumes/Test"), volume.mountPoint());
		assertTrue(webdav.log.contains("id=32"));
		try (var left = Files.list(tmp.resolve("TryggUSB"))) {
			assertEquals(0, left.count());
		}
		assertThrows(MountException.class, () -> mounter(MacVolumeMounter.Mode.FSKIT, Optional.of("cryptomatorfs")).mount(request("A")));
		assertThrows(MountException.class, () -> mounter(MacVolumeMounter.Mode.FSKIT, Optional.empty()).mount(request("A")));
	}

	@Test
	void busyVolumeStaysMountedUntilForced() throws Exception {
		var volume = mounter(MacVolumeMounter.Mode.AUTO, Optional.of("x")).mount(request("A"));
		fskit.busy = true;
		assertThrows(MountException.class, volume::unmount);
		assertFalse(fskit.log.contains("close"));
		volume.close();
		assertEquals(List.of("name=A", "forced", "close"), fskit.log);
	}

	@Test
	void hostileNamesCannotEscapeTheMountRoot() throws Exception {
		Path root = tmp.resolve("r");
		for (String name : List.of("../../ut", "/etc", "..", "", "a\nb\u0000", "~", "x".repeat(500), "😀")) {
			Path made = MacVolumeMounter.createMountPoint(root, name);
			assertEquals(root, made.normalize().getParent(), name);
		}
		assertNotEquals(MacVolumeMounter.createMountPoint(root, "lik"), MacVolumeMounter.createMountPoint(root, "lik"));
	}

	@Test
	void existingContentIsNeverDeleted() throws Exception {
		var volume = mounter(MacVolumeMounter.Mode.AUTO, Optional.of("x")).mount(request("A"));
		Path file = Files.writeString(volume.mountPoint().resolve("fil"), "viktig");
		volume.unmount();
		assertTrue(Files.exists(file));
	}

	/** Prøver den ekte WebDAV-tenaren over HTTP. Berre sjølve monteringa på Mac manglar. */
	@Test
	void realWebDavServerReadsAndWrites() throws Exception {
		var vault = TestVault.create(tmp.resolve("kvelv"));
		Path root = vault.getPath("/");
		var mount = new FallbackMounter().forFileSystem(root).setLoopbackPort(0).setVolumeId("abc123").mount();
		try (var client = HttpClient.newHttpClient()) {
			var base = ((Mountpoint.WithUri) mount.getMountpoint()).uri().toString().replaceFirst("^dav", "http").replaceAll("/$", "");
			var uri = URI.create(base + "/fil.txt");
			var put = client.send(HttpRequest.newBuilder(uri).PUT(HttpRequest.BodyPublishers.ofString("hei")).build(), HttpResponse.BodyHandlers.discarding());
			assertEquals(HttpURLConnection.HTTP_CREATED, put.statusCode());
			assertEquals("hei", Files.readString(root.resolve("fil.txt")));
			var get = client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
			assertEquals("hei", get.body());
			// Byte av ei fil som finst, slik mange program lagrar.
			var newer = URI.create(base + "/ny.tmp");
			client.send(HttpRequest.newBuilder(newer).PUT(HttpRequest.BodyPublishers.ofString("nytt innhald")).build(), HttpResponse.BodyHandlers.discarding());
			var move = client.send(HttpRequest.newBuilder(newer).method("MOVE", HttpRequest.BodyPublishers.noBody()).header("Destination", uri.toString()).header("Overwrite", "T").build(), HttpResponse.BodyHandlers.discarding());
			assertEquals(HttpURLConnection.HTTP_NO_CONTENT, move.statusCode());
			assertEquals("nytt innhald", Files.readString(root.resolve("fil.txt")));
			assertFalse(Files.exists(root.resolve("ny.tmp")));
			var wrong = client.send(HttpRequest.newBuilder(URI.create(base.replace("abc123", "gjetta") + "/fil.txt")).build(), HttpResponse.BodyHandlers.discarding());
			assertEquals(404, wrong.statusCode());
		} finally {
			mount.unmount();
			mount.close();
			vault.close();
		}
	}

	@Test
	void findsExtensionOnlyOnSupportedMac() throws Exception {
		Path app = tmp.resolve("Cryptomator.app");
		Files.createDirectories(app.resolve("Contents/Extensions/X.appex"));
		var apps = List.of(app);
		assertEquals(Optional.of("cryptomatorfs"), FsKitExtensions.find("Mac OS X", "27.3.1", "aarch64", Optional.empty(), apps));
		assertEquals(Optional.of("tryggusbfs"), FsKitExtensions.find("Mac OS X", "27.3.1", "aarch64", Optional.of(app.resolve("Contents")), apps));
		assertTrue(FsKitExtensions.find("Mac OS X", "26.4", "aarch64", Optional.empty(), apps).isEmpty());
		assertTrue(FsKitExtensions.find("Mac OS X", "27.3.1", "x86_64", Optional.empty(), apps).isEmpty());
		assertTrue(FsKitExtensions.find("Mac OS X", "27.3.1", "aarch64", Optional.empty(), List.of()).isEmpty());
	}
}
