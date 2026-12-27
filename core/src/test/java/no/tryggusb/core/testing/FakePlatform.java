// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.testing;

import no.tryggusb.core.platform.MachineKeyProvider;
import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;
import no.tryggusb.core.platform.VolumeMounter;

import java.nio.file.Path;

/** BERRE FOR TESTAR. Ei liksommaskin. «Monteringa» gir berre rota i det opne filsystemet attende. */
public final class FakePlatform implements Platform {

	private final String name;
	private final Path state;
	public final SoftwareKeys keys;
	public volatile UsbWatcher.Listener usb;
	public volatile MountRequest lastMount;
	public volatile boolean filesInUse;
	/** Så mange gonger seier disken «i bruk» før han let seg løysa ut. */
	public final java.util.concurrent.atomic.AtomicInteger busyUnmounts = new java.util.concurrent.atomic.AtomicInteger();
	public volatile boolean mountFails;

	public FakePlatform(String name, Path home) {
		this.name = name;
		this.state = home.resolve("tilstand");
		this.keys = new SoftwareKeys(home.resolve("brikke"));
	}

	public void plugIn(UsbVolume volume) {
		usb.attached(volume);
	}

	public void pullOut(UsbVolume volume) {
		usb.detached(volume);
	}

	@Override
	public String id() {
		return "test";
	}

	@Override
	public boolean isSupported() {
		return true;
	}

	@Override
	public String machineName() {
		return name;
	}

	@Override
	public Path stateDirectory() {
		return state;
	}

	@Override
	public MachineKeyProvider machineKeys() {
		return keys;
	}

	@Override
	public VolumeMounter mounter() {
		return new VolumeMounter() {
			@Override
			public boolean isAvailable() {
				return true;
			}

			@Override
			public String unavailableReason() {
				return "";
			}

			@Override
			public MountedVolume mount(MountRequest request) throws MountException {
				if (mountFails) {
					throw new MountException("Testfeil");
				}
				lastMount = request;
				return new MountedVolume() {
					@Override
					public Path mountPoint() {
						return request.root();
					}

					@Override
					public void unmount() throws MountException {
						if (filesInUse || busyUnmounts.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
							throw new MountException("I bruk");
						}
					}

					@Override
					public void unmountForced() {
					}
				};
			}
		};
	}

	@Override
	public UsbWatcher usbWatcher() {
		return new UsbWatcher() {
			@Override
			public void start(Listener listener) {
				usb = listener;
			}

			@Override
			public void close() {
			}
		};
	}
}
