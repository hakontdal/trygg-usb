// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.DriveStatus.State;
import no.tryggusb.core.TryggUsbException.Code;
import no.tryggusb.core.platform.MountException;
import no.tryggusb.core.platform.MountRequest;
import no.tryggusb.core.platform.MountedVolume;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.UsbVolume;
import no.tryggusb.core.platform.UsbWatcher;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Den felles automatikken: USB inn, lås opp, monter, lås att.
 * <p>
 * Kvar eining har si eiga kø, så ei treg eining stoppar ikkje dei andre. Metodane som kastar
 * {@link TryggUsbException}, ventar til jobben er ferdig. Kall dei aldri frå vindaugstråden.
 */
public final class TryggUsb implements AutoCloseable {

	private static final System.Logger LOG = System.getLogger(TryggUsb.class.getName());
	private static final int UNMOUNT_ATTEMPTS = 4;
	private static final long UNMOUNT_PAUSE_MILLIS = 1000;

	/** Kalla frå bakgrunnstrådar. */
	public interface Listener {

		void driveChanged(DriveStatus status);

		void driveRemoved(DriveStatus status);

		/** Framdrift når alt blir kryptert på nytt. {@code total} kan vera 0 når eininga er tom. */
		default void progress(DriveStatus status, long done, long total) {
		}
	}

	private interface Job<T> {
		T run() throws TryggUsbException;
	}

	private final Platform platform;
	private final LocalStore local;
	private final Map<String, Drive> drives = new ConcurrentHashMap<>();
	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private UsbWatcher watcher;
	private volatile boolean closed;

	public TryggUsb(Platform platform) {
		this.platform = platform;
		this.local = new LocalStore(platform.stateDirectory());
	}

	/** Startar USB-oppdaging og automatisk opplåsing. Kan kallast éin gong. */
	public synchronized void start(Listener listener) {
		if (watcher != null || closed) {
			throw new IllegalStateException("Alt starta eller lukka");
		}
		listeners.add(listener);
		platform.extras().ifPresent(extras -> extras.onSuspend(this::lockAll));
		watcher = platform.usbWatcher();
		watcher.start(new UsbWatcher.Listener() {
			@Override
			public void attached(UsbVolume volume) {
				attach(volume, true);
			}

			@Override
			public void detached(UsbVolume volume) {
				detach(volume);
			}
		});
	}

	void addListener(Listener listener) {
		listeners.add(listener);
	}

	/** Meld inn eit volum for hand. Brukt av kommandolinja og testane. */
	void attach(UsbVolume volume, boolean autoUnlock) {
		if (closed) {
			return;
		}
		var drive = new Drive(volume);
		if (drives.putIfAbsent(volume.id(), drive) != null) {
			drive.queue.shutdown();
			return;
		}
		drive.execute(() -> drive.detect(autoUnlock));
	}

	void detach(UsbVolume volume) {
		var drive = drives.remove(volume.id());
		if (drive != null) {
			drive.gone = true;
			drive.execute(drive::removed);
			drive.queue.shutdown();
		}
	}

	public List<DriveStatus> drives() {
		return drives.values().stream().map(d -> d.status).toList();
	}

	/**
	 * Lås opp og monter.
	 *
	 * @param acceptOlder     brukaren godtek ei eldre tilgangsfil. Eininga blir opna berre for lesing
	 * @param acceptKeyChange brukaren har stadfesta at hovudnøkkelen er bytt med vilje
	 */
	public void unlock(String volumeId, boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> {
			drive.unlock(acceptOlder, acceptKeyChange);
			return null;
		});
	}

	/** Kastar IN_USE dersom filer er opne og {@code force} er usann. */
	public void lock(String volumeId, boolean force) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> {
			drive.lock(force);
			return null;
		});
	}

	/** Låser alt, også om filer er opne. Ventar høgst om lag to sekund, og held så fram i bakgrunnen. */
	public void lockAll() {
		var jobs = new ArrayList<CompletableFuture<Void>>();
		for (var drive : drives.values()) {
			try {
				jobs.add(CompletableFuture.runAsync(() -> {
					try {
						drive.lock(true);
					} catch (TryggUsbException e) {
						LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å låsa ei USB-eining: " + e.code());
					}
				}, drive.queue));
			} catch (RejectedExecutionException e) {
				// eininga er alt på veg ut
			}
		}
		try {
			CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).get(2, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			LOG.log(System.Logger.Level.WARNING, "Låsinga er ikkje ferdig enno");
		}
	}

	/** Låser og ber operativsystemet om trygg utløysing. */
	public void eject(String volumeId) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> {
			drive.lock(false);
			var extras = platform.extras().filter(e -> e.canEject(drive.volume)) //
					.orElseThrow(() -> new TryggUsbException(Code.BAD_REQUEST, "USB-eininga er låst. Løys henne ut på vanleg måte i operativsystemet.")); //
			try {
				extras.eject(drive.volume);
			} catch (IOException e) {
				throw new TryggUsbException(Code.IN_USE, "USB-eininga er låst, men eit anna program brukar henne framleis.", e);
			}
			return null;
		});
	}

	/** Første steg i å ta ei ny eining i bruk. Ingenting blir skrive før {@link PreparedRecovery#commit}. */
	public PreparedRecovery prepareCreate(String volumeId) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> {
			drive.usb.checkCanCreate();
			return null;
		});
		return new Prepared(recovery -> drive.call(() -> {
			drive.busy();
			try {
				drive.usb.create(recovery);
			} catch (TryggUsbException e) {
				drive.detect(false);
				throw e;
			}
			drive.unlock(false, false);
			return null;
		}));
	}

	/** Første steg i å byta gjenopprettingsorda. Sjølve bytet krypterer alt på nytt. */
	public PreparedRecovery prepareNewRecovery(String volumeId) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> drive.usb.machines());
		return new Prepared(recovery -> drive.call(() -> {
			drive.whileLocked(() -> drive.usb.replaceRecovery(recovery, drive::progress));
			return null;
		}));
	}

	/** Legg til denne maskina med dei 24 orda. Vis lista til brukaren, og kall deretter {@link #unlock}. */
	public List<MachineInfo> enroll(String volumeId, String words) throws TryggUsbException {
		var drive = drive(volumeId);
		return drive.call(() -> {
			drive.requireLocked();
			var machines = drive.usb.enroll(words);
			drive.set(State.LOCKED, null);
			return machines;
		});
	}

	public List<MachineInfo> machines(String volumeId) throws TryggUsbException {
		var drive = drive(volumeId);
		return drive.call(() -> drive.usb.machines());
	}

	/** Seks ord som er like på alle maskiner med same hovudnøkkel. */
	public List<String> keyWords(String volumeId) throws TryggUsbException {
		var drive = drive(volumeId);
		return drive.call(() -> drive.usb.keyWords());
	}

	/** Fjernar ei maskin. Eininga blir låst, alt blir kryptert på nytt, og eininga blir opna att om ho var open. */
	public void removeMachine(String volumeId, String kid) throws TryggUsbException {
		var drive = drive(volumeId);
		drive.call(() -> {
			drive.whileLocked(() -> drive.usb.removeMachine(kid, drive::progress));
			return null;
		});
	}

	/** Stoppar USB-oppdaginga og låser alt. Ventar til pågåande arbeid er ferdig, høgst ti sekund. */
	@Override
	public void close() {
		synchronized (this) {
			if (closed) {
				return;
			}
			closed = true;
			if (watcher != null) {
				watcher.close();
			}
		}
		lockAll();
		for (var drive : drives.values()) {
			drive.queue.shutdown();
		}
		for (var drive : drives.values()) {
			try {
				if (!drive.queue.awaitTermination(10, TimeUnit.SECONDS)) {
					LOG.log(System.Logger.Level.WARNING, "Avsluttar før ei USB-eining er ferdig låst");
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
		drives.clear();
	}

	private Drive drive(String volumeId) throws TryggUsbException {
		var drive = drives.get(volumeId);
		if (drive == null) {
			throw new TryggUsbException(Code.IO, "USB-eininga er ikkje kopla til lenger.");
		}
		return drive;
	}

	private void notify(java.util.function.Consumer<Listener> event) {
		for (var listener : listeners) {
			try {
				event.accept(listener);
			} catch (RuntimeException e) {
				LOG.log(System.Logger.Level.WARNING, "Feil i ein lyttar", e);
			}
		}
	}

	/** Éi tilkopla eining. Alt utanom {@code status} og {@code gone} blir berre rørt frå køa. */
	private final class Drive {

		private final UsbVolume volume;
		private final UsbDrive usb;
		private final ExecutorService queue;
		private volatile DriveStatus status;
		private volatile boolean gone;
		private UsbDrive.Session session;
		private MountedVolume mounted;

		Drive(UsbVolume volume) {
			this.volume = volume;
			this.usb = new UsbDrive(volume.root(), local, platform.machineKeys(), platform.machineName(), platform.id());
			this.queue = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("tryggusb-eining-", 0).factory());
			this.status = new DriveStatus(volume, State.BUSY, null, false, null);
		}

		void execute(Runnable job) {
			try {
				queue.execute(() -> {
					try {
						job.run();
					} catch (RuntimeException e) {
						LOG.log(System.Logger.Level.ERROR, "Uventa feil", e);
						set(State.ERROR, new TryggUsbException(Code.IO, "Uventa feil i TryggUSB.", e));
					}
				});
			} catch (RejectedExecutionException e) {
				// eininga er på veg ut
			}
		}

		<T> T call(Job<T> job) throws TryggUsbException {
			try {
				return queue.submit(() -> {
					if (gone) {
						throw new TryggUsbException(Code.IO, "USB-eininga er ikkje kopla til lenger.");
					}
					return job.run();
				}).get();
			} catch (ExecutionException e) {
				if (e.getCause() instanceof TryggUsbException t) {
					throw t;
				}
				throw new TryggUsbException(Code.IO, "Uventa feil i TryggUSB.", e.getCause());
			} catch (RejectedExecutionException e) {
				throw new TryggUsbException(Code.IO, "USB-eininga er ikkje kopla til lenger.", e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new TryggUsbException(Code.IO, "Avbrote.", e);
			}
		}

		void set(State state, TryggUsbException problem) {
			var mountPoint = state == State.MOUNTED && mounted != null ? mounted.mountPoint() : null;
			status = new DriveStatus(volume, state, mountPoint, session != null && session.readOnly(), problem);
			if (!gone) {
				TryggUsb.this.notify(l -> l.driveChanged(status));
			}
		}

		void busy() {
			set(State.BUSY, null);
		}

		void progress(long done, long total) {
			TryggUsb.this.notify(l -> l.progress(status, done, total));
		}

		void detect(boolean autoUnlock) {
			try {
				if (!usb.isTryggUsb()) {
					set(State.NOT_TRYGGUSB, null);
				} else if (!usb.isKnownHere()) {
					set(State.UNKNOWN_MACHINE, null);
				} else if (autoUnlock) {
					unlock(false, false);
				} else {
					set(State.LOCKED, null);
				}
			} catch (TryggUsbException e) {
				// unlock har alt meldt tilstanden
				if (status.state() == State.BUSY) {
					set(State.ERROR, e);
				}
			}
		}

		void unlock(boolean acceptOlder, boolean acceptKeyChange) throws TryggUsbException {
			if (mounted != null) {
				return;
			}
			busy();
			try {
				if (!platform.mounter().isAvailable()) {
					throw new TryggUsbException(Code.MOUNT_FAILED, platform.mounter().unavailableReason());
				}
				session = usb.open(acceptOlder, acceptKeyChange, this::progress);
				mounted = platform.mounter().mount(new MountRequest(session.root(), volumeName(), HexFormat.of().formatHex(session.stickId()), session.readOnly()));
				set(State.MOUNTED, null);
			} catch (MountException e) {
				closeSession();
				LOG.log(System.Logger.Level.WARNING, "Monteringa feila", e);
				var problem = new TryggUsbException(Code.MOUNT_FAILED, "Klarte ikkje å visa innhaldet som ein disk. " + e.getMessage(), e);
				set(State.ERROR, problem);
				throw problem;
			} catch (TryggUsbException e) {
				closeSession();
				set(switch (e.code()) {
					case OLDER, KEY_CHANGED -> State.NEEDS_ANSWER;
					case NO_ACCESS -> State.UNKNOWN_MACHINE;
					case NOT_TRYGGUSB -> State.NOT_TRYGGUSB;
					default -> State.ERROR;
				}, e);
				throw e;
			} catch (RuntimeException e) {
				closeSession();
				set(State.ERROR, new TryggUsbException(Code.IO, "Uventa feil i TryggUSB.", e));
				throw e;
			}
		}

		private String volumeName() {
			var label = volume.label() == null ? "" : volume.label().replaceAll("[^\\p{L}\\p{N} _-]", "").strip();
			return label.isEmpty() || label.equalsIgnoreCase("TryggUSB") ? "TryggUSB" : "TryggUSB " + label;
		}

		void lock(boolean force) throws TryggUsbException {
			if (mounted != null) {
				try {
					unmount(force ? 1 : UNMOUNT_ATTEMPTS);
				} catch (MountException e) {
					if (!force) {
						throw new TryggUsbException(Code.IN_USE, "Filer på disken er i bruk. Lukk dei, og prøv att.", e);
					}
					try {
						mounted.unmountForced();
					} catch (MountException e2) {
						// filsystemet blir lukka uansett, så nøkkelen er ute av bruk
						LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å tvinga fråkopling av disken", e2);
					}
				}
				mounted = null;
				closeSession();
				set(State.LOCKED, null);
			}
		}

		/** Finder og Utforskar held ofte disken nokre sekund etter at brukaren er ferdig. Då hjelper det å prøva att. */
		private void unmount(int attempts) throws MountException {
			for (int attempt = 1; ; attempt++) {
				try {
					mounted.unmount();
					return;
				} catch (MountException e) {
					if (attempt >= attempts || gone) {
						throw e;
					}
				}
				try {
					Thread.sleep(UNMOUNT_PAUSE_MILLIS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new MountException("Låsinga vart avbroten");
				}
			}
		}

		void requireLocked() throws TryggUsbException {
			if (mounted != null) {
				throw new TryggUsbException(Code.IN_USE, "Lås USB-eininga først.");
			}
		}

		void whileLocked(Work work) throws TryggUsbException {
			boolean wasOpen = mounted != null;
			lock(false);
			busy();
			try {
				work.run();
			} catch (TryggUsbException e) {
				reopen(wasOpen);
				throw e;
			}
			reopen(wasOpen);
		}

		private void reopen(boolean wasOpen) {
			if (gone) {
				return;
			}
			try {
				if (wasOpen) {
					unlock(false, false);
				} else {
					set(State.LOCKED, null);
				}
			} catch (TryggUsbException e) {
				LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å opna USB-eininga att: " + e.code());
			}
		}

		/** Eininga vart dregen ut. */
		void removed() {
			if (mounted != null) {
				try {
					mounted.unmountForced();
				} catch (MountException e) {
					LOG.log(System.Logger.Level.WARNING, "Klarte ikkje å fjerna disken etter at USB-eininga vart dregen ut", e);
				}
				mounted = null;
			}
			closeSession();
			status = new DriveStatus(volume, State.LOCKED, null, false, null);
			TryggUsb.this.notify(l -> l.driveRemoved(status));
		}

		/** Lukkinga av cryptofs overskriv hovudnøkkelen, også når filene ikkje kan skrivast ferdig. */
		private void closeSession() {
			if (session != null) {
				try {
					session.close();
				} catch (IOException | RuntimeException e) {
					LOG.log(System.Logger.Level.WARNING, "Nokre filer kan vera uferdige, fordi USB-eininga vart borte eller ikkje svara");
				}
				session = null;
			}
		}
	}

	private interface Work {
		void run() throws TryggUsbException;
	}

	private interface Commit {
		void accept(RecoveryKey recovery) throws TryggUsbException;
	}

	private static final class Prepared implements PreparedRecovery {

		private final RecoveryKey recovery = RecoveryKey.generate(new SecureRandom());
		private final List<Integer> positions = new SecureRandom().ints(1, 25).distinct().limit(4).sorted().boxed().toList();
		private final Commit commit;
		private boolean done;

		Prepared(Commit commit) {
			this.commit = commit;
		}

		@Override
		public synchronized List<String> words() {
			requireOpen();
			return recovery.words();
		}

		@Override
		public List<Integer> confirmPositions() {
			return positions;
		}

		@Override
		public synchronized void commit(List<String> confirmWords) throws TryggUsbException {
			requireOpen();
			var words = recovery.words();
			if (confirmWords == null || confirmWords.size() != positions.size()) {
				throw new TryggUsbException(Code.WRONG_WORDS, "Skriv inn alle dei fire orda.");
			}
			for (int i = 0; i < positions.size(); i++) {
				if (confirmWords.get(i) == null || !RecoveryWords.same(words.get(positions.get(i) - 1), confirmWords.get(i))) {
					throw new TryggUsbException(Code.WRONG_WORDS, "Ord nummer " + positions.get(i) + " stemmer ikkje. Sjekk det du har skrive ned.");
				}
			}
			commit.accept(recovery);
			close();
		}

		private void requireOpen() {
			if (done) {
				throw new IllegalStateException("Alt brukt eller avbrote");
			}
		}

		@Override
		public synchronized void close() {
			done = true;
			recovery.close();
		}
	}
}
