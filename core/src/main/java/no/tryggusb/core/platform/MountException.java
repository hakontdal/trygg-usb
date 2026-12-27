// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

/** Montering eller fråkopling feila. */
public class MountException extends Exception {

	public MountException(String message) {
		super(message);
	}

	public MountException(String message, Throwable cause) {
		super(message, cause);
	}
}
