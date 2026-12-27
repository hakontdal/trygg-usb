// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

/** Melder frå når USB-lagring blir kopla til eller frå. */
public interface UsbWatcher extends AutoCloseable {

	/** Melder først alt som er kopla til no, deretter endringar. Blir kalla éin gong. */
	void start(Listener listener);

	@Override
	void close();

	/** Kall kan koma frå kva tråd som helst. Kjernen legg dei i kø. */
	interface Listener {

		void attached(UsbVolume volume);

		void detached(UsbVolume volume);
	}
}
