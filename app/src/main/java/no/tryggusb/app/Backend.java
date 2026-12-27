// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.MachineInfo;
import no.tryggusb.core.PreparedRecovery;
import no.tryggusb.core.TryggUsbException;

import java.util.List;

/** Det vindauget treng frå kjernen. Testane brukar ein falsk variant. */
interface Backend {

	void unlock(String volumeId, boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException;

	void lock(String volumeId, boolean force) throws TryggUsbException;

	void eject(String volumeId) throws TryggUsbException;

	PreparedRecovery prepareCreate(String volumeId) throws TryggUsbException;

	PreparedRecovery prepareNewRecovery(String volumeId) throws TryggUsbException;

	List<MachineInfo> enroll(String volumeId, String words) throws TryggUsbException;

	List<MachineInfo> machines(String volumeId) throws TryggUsbException;

	List<String> keyWords(String volumeId) throws TryggUsbException;

	void removeMachine(String volumeId, String kid) throws TryggUsbException;

	/** Låser alt. Blir kalla når programmet avsluttar. */
	void close();
}
