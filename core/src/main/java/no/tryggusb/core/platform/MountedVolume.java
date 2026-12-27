// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.nio.file.Path;

/** Ein montert disk. Kjernen lukkar filsystemet først etter at disken er kopla frå. */
public interface MountedVolume extends AutoCloseable {

	/** Til dømes E:\ eller /Volumes/TryggUSB. */
	Path mountPoint();

	/** Vanleg fråkopling. Kastar når filer er i bruk, og då er disken framleis montert. */
	void unmount() throws MountException;

	/** Tvinga fråkopling, brukt når USB-eininga alt er borte eller brukaren tvingar låsing. */
	void unmountForced() throws MountException;

	/** Prøver vanleg fråkopling først, så tvinga. Kastar ikkje. */
	@Override
	default void close() {
		try {
			unmount();
		} catch (MountException e) {
			try {
				unmountForced();
			} catch (MountException e2) {
				e2.addSuppressed(e);
				System.getLogger(MountedVolume.class.getName()).log(System.Logger.Level.WARNING, "Klarte ikkje å kopla frå disken", e2);
			}
		}
	}
}
