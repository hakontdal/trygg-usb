// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Alt kjernen treng frå operativsystemet. Kvar plattformmodul har éin implementasjon,
 * registrert for {@link java.util.ServiceLoader}, med konstruktør utan argument.
 */
public interface Platform {

	/** "windows" eller "macos". Blir lagra i maskinlista på eininga. */
	String id();

	/** Nei på feil operativsystem. Skal ikkje kasta. */
	boolean isSupported();

	/** Namnet på maskina slik brukaren kjenner det. */
	String machineName();

	/** Mappe på intern disk for lokal tilstand. Aldri på USB-eininga. */
	Path stateDirectory();

	MachineKeyProvider machineKeys();

	VolumeMounter mounter();

	UsbWatcher usbWatcher();

	/** Valfrie tillegg: dvale, trygg utløysing og autostart. */
	default Optional<PlatformExtras> extras() {
		return Optional.empty();
	}
}
