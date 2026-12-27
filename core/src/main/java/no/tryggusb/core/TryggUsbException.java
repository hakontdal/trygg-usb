// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.util.List;

/** Feil med ein kode som brukargrensesnittet kan reagera på, og ei melding på nynorsk. */
public class TryggUsbException extends Exception {

	public enum Code {
		/** Eininga har ikkje TryggUSB. */
		NOT_TRYGGUSB,
		/** Eininga har TryggUSB frå før. */
		ALREADY_TRYGGUSB,
		/** Denne maskina kan ikkje opna eininga. */
		NO_ACCESS,
		/** Tilgangsfila er eldre enn sist. Kan opnast berre for lesing. */
		OLDER,
		/** Hovudnøkkelen er bytt. Brukaren må stadfesta. Sjå {@link #change()}. */
		KEY_CHANGED,
		/** Tilgangsfila eller kvelven er øydelagd eller endra. */
		DAMAGED,
		/** Gjenopprettingsorda er feil skrivne, eller høyrer ikkje til eininga. */
		WRONG_WORDS,
		NO_SPACE,
		/** Eininga er open, eller filer er i bruk. */
		IN_USE,
		/** Tryggleiksbrikka manglar eller svarar ikkje. */
		KEY_UNAVAILABLE,
		/** Disken kunne ikkje visast, til dømes fordi WinFsp manglar. */
		MOUNT_FAILED,
		BAD_REQUEST,
		IO
	}

	/** Det brukaren må sjå før han eller ho kan godta ein ny hovudnøkkel. */
	public record KeyChange(List<MachineInfo> machines, List<String> keyWords) {
	}

	private final Code code;
	private final transient KeyChange change;

	public TryggUsbException(Code code, String message) {
		this(code, message, null, null);
	}

	public TryggUsbException(Code code, String message, Throwable cause) {
		this(code, message, cause, null);
	}

	TryggUsbException(Code code, String message, Throwable cause, KeyChange change) {
		super(message, cause);
		this.code = code;
		this.change = change;
	}

	public Code code() {
		return code;
	}

	/** Berre sett når {@link #code()} er {@link Code#KEY_CHANGED}. */
	public KeyChange change() {
		return change;
	}
}
