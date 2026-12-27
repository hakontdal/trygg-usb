// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

/** Brikka manglar, nøkkelen er borte, eller operasjonen vart nekta. */
public class MachineKeyException extends Exception {

	public MachineKeyException(String message) {
		super(message);
	}

	public MachineKeyException(String message, Throwable cause) {
		super(message, cause);
	}
}
