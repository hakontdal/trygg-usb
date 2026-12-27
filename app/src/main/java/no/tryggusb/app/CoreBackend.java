// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import no.tryggusb.core.MachineInfo;
import no.tryggusb.core.PreparedRecovery;
import no.tryggusb.core.TryggUsb;
import no.tryggusb.core.TryggUsbException;

import java.util.List;

/** Sender alt vidare til kjernen. */
record CoreBackend(TryggUsb core) implements Backend {

	@Override
	public void unlock(String volumeId, boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException {
		core.unlock(volumeId, acceptOlder, acceptKeyChange);
	}

	@Override
	public void lock(String volumeId, boolean force) throws TryggUsbException {
		core.lock(volumeId, force);
	}

	@Override
	public void eject(String volumeId) throws TryggUsbException {
		core.eject(volumeId);
	}

	@Override
	public PreparedRecovery prepareCreate(String volumeId) throws TryggUsbException {
		return core.prepareCreate(volumeId);
	}

	@Override
	public PreparedRecovery prepareNewRecovery(String volumeId) throws TryggUsbException {
		return core.prepareNewRecovery(volumeId);
	}

	@Override
	public List<MachineInfo> enroll(String volumeId, String words) throws TryggUsbException {
		return core.enroll(volumeId, words);
	}

	@Override
	public List<MachineInfo> machines(String volumeId) throws TryggUsbException {
		return core.machines(volumeId);
	}

	@Override
	public List<String> keyWords(String volumeId) throws TryggUsbException {
		return core.keyWords(volumeId);
	}

	@Override
	public void removeMachine(String volumeId, String kid) throws TryggUsbException {
		core.removeMachine(volumeId, kid);
	}

	@Override
	public void close() {
		core.close();
	}
}
