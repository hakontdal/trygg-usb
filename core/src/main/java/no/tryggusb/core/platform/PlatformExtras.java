// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.io.IOException;

/** Funksjonar som ikkje alle plattformer har. */
public interface PlatformExtras {

	/** Kallar {@code lockAll} rett før dvale. Må vera ferdig på om lag 2 sekund. */
	void onSuspend(Runnable lockAll);

	boolean canEject(UsbVolume volume);

	void eject(UsbVolume volume) throws IOException;

	boolean autostartSupported();

	boolean autostartEnabled();

	void setAutostart(boolean on) throws IOException;
}
