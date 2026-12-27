// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.platform.UsbVolume;

import java.nio.file.Path;

/**
 * Tilstanden til éi tilkopla USB-eining.
 *
 * @param mountPoint disken med dei opne filene, berre sett når tilstanden er MOUNTED
 * @param problem    kvifor eininga ikkje er open, elles {@code null}
 */
public record DriveStatus(UsbVolume volume, State state, Path mountPoint, boolean readOnly, TryggUsbException problem) {

	public enum State {
		/** Vanleg USB-eining utan TryggUSB. */
		NOT_TRYGGUSB,
		/** TryggUSB-eining som denne maskina ikkje er godkjend for. Tilby gjenopprettingsorda. */
		UNKNOWN_MACHINE,
		/** Godkjend, men ikkje open. */
		LOCKED,
		/** Opning, låsing, oppretting eller nøkkelbyte pågår. */
		BUSY,
		/** Open og synleg som disk. */
		MOUNTED,
		/** Brukaren må svara før eininga blir opna. {@code problem} har koden OLDER eller KEY_CHANGED. */
		NEEDS_ANSWER,
		/** {@code problem} forklarar kva som er gale. */
		ERROR
	}
}
