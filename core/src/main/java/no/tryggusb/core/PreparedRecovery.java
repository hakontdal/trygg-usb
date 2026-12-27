// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.util.List;

/**
 * Nye gjenopprettingsord som brukaren må ta vare på før noko blir endra på eininga.
 * Lukk alltid objektet, også når brukaren avbryt.
 */
public interface PreparedRecovery extends AutoCloseable {

	/** Dei 24 orda. Dei må ikkje loggast, lagrast eller leggjast på utklippstavla automatisk. */
	List<String> words();

	/** Fire posisjonar mellom 1 og 24, i stigande rekkjefølgje, som brukaren skal skriva inn att. */
	List<Integer> confirmPositions();

	/**
	 * Utfører endringa. Kastar WRONG_WORDS utan å endra noko dersom kontrollorda er feil. Då kan ein prøva på nytt.
	 *
	 * @param confirmWords orda på {@link #confirmPositions()}, i same rekkjefølgje
	 */
	void commit(List<String> confirmWords) throws TryggUsbException;

	@Override
	void close();
}
