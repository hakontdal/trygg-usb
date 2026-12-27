// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

/** Lagar og hentar nøklar i tryggleiksbrikka. Det er éin nøkkel per USB-eining. */
public interface MachineKeyProvider {

	/** Er brikka til stades og brukande? Skal ikkje kasta. */
	boolean isAvailable();

	/** Forklaring til brukaren når {@link #isAvailable()} er nei. */
	String unavailableReason();

	/**
	 * Lagar ein ny nøkkel. Skal aldri falla tilbake til ein programvarenøkkel.
	 *
	 * @param kid tilfeldig ID på forma "m." + 22 teikn base64url. Kan brukast i nøkkelnamnet.
	 */
	MachineKey create(String kid) throws MachineKeyException;

	/** Hentar ein nøkkel som er laga før. */
	MachineKey load(String keyRef) throws MachineKeyException;

	/** Slettar nøkkelen. Ingen feil dersom han alt er borte. */
	void delete(String keyRef) throws MachineKeyException;
}
