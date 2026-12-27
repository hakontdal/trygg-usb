// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

/** Viser det opne innhaldet som ein disk. */
public interface VolumeMounter {

	/** Skal ikkje kasta. */
	boolean isAvailable();

	/** Forklaring til brukaren når {@link #isAvailable()} er nei, til dømes at WinFsp manglar. */
	String unavailableReason();

	MountedVolume mount(MountRequest request) throws MountException;
}
