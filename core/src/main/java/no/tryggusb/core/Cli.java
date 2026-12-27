// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import no.tryggusb.core.platform.MachineKeyException;
import no.tryggusb.core.platform.MachineKeySelfTest;
import no.tryggusb.core.platform.Platform;
import no.tryggusb.core.platform.UsbVolume;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.ServiceLoader;

/** Kommandolinja. Same funksjonar som vindauget, til testing og feilsøking. */
public final class Cli {

	private static final String USAGE = """
			TryggUSB

			  sjolvtest             Prøv tryggleiksbrikka på denne maskina. Endrar ingenting på USB
			  auto                  Vent på USB-einingar, og opna dei automatisk
			  status      <sti>     Vis kva slags USB-eining det er
			  opprett     <sti>     Ta ei USB-eining i bruk. Filer som ligg der frå før, blir ikkje rørte
			  opna        <sti>     Opna USB-eininga til du trykkjer Enter
			  legg-til    <sti>     Godkjenn denne maskina med gjenopprettingsorda
			  maskiner    <sti>     Vis maskinene som har tilgang
			  fjern       <sti> <id>  Fjern ei maskin og krypter alt på nytt
			  nye-ord     <sti>     Lag nye gjenopprettingsord og krypter alt på nytt

			<sti> er rota på USB-eininga, til dømes E:\\ eller /Volumes/MINNE
			""";

	private final Platform platform;
	private final BufferedReader in;
	private final PrintStream out;

	Cli(Platform platform, BufferedReader in, PrintStream out) {
		this.platform = platform;
		this.in = in;
		this.out = out;
	}

	public static void main(String[] args) {
		var console = System.console();
		var charset = console != null ? console.charset() : Charset.defaultCharset();
		var in = new BufferedReader(new InputStreamReader(System.in, charset));
		if (args.length == 0) {
			System.out.print(USAGE);
			System.exit(2);
		}
		var platform = findPlatform();
		if (platform == null) {
			System.err.println("TryggUSB har ikkje støtte for dette operativsystemet, eller plattformdelen manglar.");
			System.exit(1);
		}
		System.exit(new Cli(platform, in, System.out).run(args));
	}

	/** Finn plattformdelen som passar til operativsystemet. Null når ingen passar. */
	public static Platform findPlatform() {
		return ServiceLoader.load(Platform.class).stream().map(ServiceLoader.Provider::get).filter(Platform::isSupported).findFirst().orElse(null);
	}

	int run(String... args) {
		try {
			switch (args[0]) {
				case "sjolvtest" -> selfTest();
				case "auto" -> auto();
				case "fjern" -> withDrive(args, 3, (app, id) -> remove(app, id, args[2]));
				case "status" -> withDrive(args, 2, this::status);
				case "opprett" -> withDrive(args, 2, this::create);
				case "opna" -> withDrive(args, 2, this::open);
				case "legg-til" -> withDrive(args, 2, this::enroll);
				case "maskiner" -> withDrive(args, 2, (app, id) -> printMachines(app.machines(id), app.keyWords(id)));
				case "nye-ord" -> withDrive(args, 2, this::newRecovery);
				default -> {
					out.print(USAGE);
					return 2;
				}
			}
			return 0;
		} catch (TryggUsbException e) {
			out.println("FEIL (" + e.code() + "): " + e.getMessage());
			for (var cause = e.getCause(); cause != null; cause = cause.getCause()) {
				out.println("  Årsak: " + cause);
			}
			return 1;
		} catch (IOException e) {
			out.println("FEIL: " + e.getMessage());
			return 1;
		}
	}

	private interface DriveAction {
		void run(TryggUsb app, String id) throws TryggUsbException, IOException;
	}

	private void withDrive(String[] args, int count, DriveAction action) throws TryggUsbException, IOException {
		if (args.length != count) {
			throw new TryggUsbException(TryggUsbException.Code.BAD_REQUEST, "Feil tal på argument. Køyr utan argument for hjelp.");
		}
		var root = Path.of(args[1]).toAbsolutePath();
		if (!Files.isDirectory(root)) {
			throw new TryggUsbException(TryggUsbException.Code.IO, "Fann ikkje " + root);
		}
		try (var app = new TryggUsb(platform)) {
			app.addListener(new Printer());
			var name = root.getFileName() == null ? "" : root.getFileName().toString();
			var volume = new UsbVolume("cli", root, name);
			app.attach(volume, false);
			action.run(app, volume.id());
		}
	}

	private void selfTest() throws TryggUsbException {
		out.println("Maskin: " + platform.machineName() + " (" + platform.id() + ")");
		var keys = platform.machineKeys();
		if (!keys.isAvailable()) {
			throw new TryggUsbException(TryggUsbException.Code.KEY_UNAVAILABLE, keys.unavailableReason());
		}
		var kid = "m." + Base64.getUrlEncoder().withoutPadding().encodeToString(new java.security.SecureRandom().generateSeed(16));
		String keyRef = null;
		try {
			try (var key = keys.create(kid)) {
				keyRef = key.keyRef();
				out.println("OK: nøkkel laga i tryggleiksbrikka");
			}
			try (var key = keys.load(keyRef)) {
				out.println("OK: nøkkelen kan hentast fram att");
				MachineKeySelfTest.run(key);
				out.println("OK: brikka og programvare reknar likt");
			}
		} catch (MachineKeyException e) {
			throw new TryggUsbException(TryggUsbException.Code.KEY_UNAVAILABLE, e.getMessage(), e);
		} finally {
			if (keyRef != null) {
				try {
					keys.delete(keyRef);
					out.println("Testnøkkelen er sletta.");
				} catch (MachineKeyException e) {
					out.println("Testnøkkelen vart ikkje sletta: " + e.getMessage());
				}
			}
		}
		var mounter = platform.mounter();
		out.println(mounter.isAvailable() ? "OK: montering er tilgjengeleg" : "MANGLAR: " + mounter.unavailableReason());
		out.println("RESULTAT: nøkkelprøva er BESTÅTT");
	}

	private void auto() throws IOException {
		try (var app = new TryggUsb(platform)) {
			app.start(new Printer());
			out.println("Ventar på USB-einingar. Trykk Enter for å låsa alt og avslutta.");
			in.readLine();
		}
	}

	private void status(TryggUsb app, String id) throws TryggUsbException {
		// machines() ventar til eininga er undersøkt
		try {
			app.machines(id);
			out.println("Denne maskina er godkjend for USB-eininga.");
		} catch (TryggUsbException e) {
			out.println(e.getMessage());
		}
	}

	private void create(TryggUsb app, String id) throws TryggUsbException, IOException {
		try (var prepared = app.prepareCreate(id)) {
			confirmWords(prepared);
			out.println("USB-eininga er klar og open. Trykk Enter for å låsa.");
			in.readLine();
		}
	}

	private void newRecovery(TryggUsb app, String id) throws TryggUsbException, IOException {
		out.println("Ta vare på dei gamle orda til dette er ferdig.");
		try (var prepared = app.prepareNewRecovery(id)) {
			confirmWords(prepared);
			out.println("Ferdig. Dei gamle orda verkar ikkje lenger.");
		}
	}

	private void confirmWords(PreparedRecovery prepared) throws TryggUsbException, IOException {
		out.println("Skriv desse 24 orda på papir. Dei er den einaste vegen inn om alle maskinene dine går tapt.");
		out.println("Orda høyrer til TryggUSB. Dei er ikkje ei kryptolommebok.");
		out.println();
		var words = prepared.words();
		for (int i = 0; i < words.size(); i++) {
			out.printf("%2d. %-10s%s", i + 1, words.get(i), i % 4 == 3 ? System.lineSeparator() : "  ");
		}
		out.println();
		while (true) {
			var answers = new ArrayList<String>();
			for (int position : prepared.confirmPositions()) {
				out.print("Ord nummer " + position + ": ");
				out.flush();
				var line = in.readLine();
				if (line == null) {
					throw new TryggUsbException(TryggUsbException.Code.BAD_REQUEST, "Avbrote. Ingenting er endra.");
				}
				answers.add(line);
			}
			try {
				prepared.commit(answers);
				return;
			} catch (TryggUsbException e) {
				if (e.code() != TryggUsbException.Code.WRONG_WORDS) {
					throw e;
				}
				out.println(e.getMessage());
			}
		}
	}

	private void open(TryggUsb app, String id) throws TryggUsbException, IOException {
		try {
			app.unlock(id, false, false);
		} catch (TryggUsbException e) {
			switch (e.code()) {
				case OLDER -> {
					out.println(e.getMessage());
					if (!yes("Opna berre for lesing?")) {
						return;
					}
					app.unlock(id, true, false);
				}
				case KEY_CHANGED -> {
					out.println(e.getMessage());
					printMachines(e.change().machines(), e.change().keyWords());
					out.println("Samanlikn dei seks orda med maskina som gjorde endringa.");
					if (!yes("Har du gjort dette sjølv, og er orda like?")) {
						return;
					}
					app.unlock(id, false, true);
				}
				default -> throw e;
			}
		}
		out.println("Open. Trykk Enter for å låsa.");
		in.readLine();
		while (true) {
			try {
				app.lock(id, false);
				return;
			} catch (TryggUsbException e) {
				out.println(e.getMessage() + " Trykk Enter for å prøva att.");
				if (in.readLine() == null) {
					return;
				}
			}
		}
	}

	private void enroll(TryggUsb app, String id) throws TryggUsbException, IOException {
		out.println("Skriv dei 24 orda på éi linje:");
		var line = in.readLine();
		printMachines(app.enroll(id, line == null ? "" : line), app.keyWords(id));
		out.println("Denne maskina er godkjend. Sjekk at du kjenner att alle maskinene i lista.");
	}

	private void remove(TryggUsb app, String id, String kid) throws TryggUsbException, IOException {
		var target = app.machines(id).stream().filter(m -> m.kid().equals(kid)).findFirst() //
				.orElseThrow(() -> new TryggUsbException(TryggUsbException.Code.BAD_REQUEST, "Fann ikkje " + kid + ". Bruk «maskiner» for å sjå lista."));
		if (yes("Fjerna «" + target.name() + "» og kryptera alt på nytt?")) {
			app.removeMachine(id, kid);
			out.println("Ferdig. Nye kontrollord: " + String.join(" ", app.keyWords(id)));
		}
	}

	/** Nei er standard. */
	private boolean yes(String question) throws IOException {
		out.print(question + " [ja/NEI] ");
		out.flush();
		var line = in.readLine();
		return line != null && line.strip().equalsIgnoreCase("ja");
	}

	private void printMachines(List<MachineInfo> machines, List<String> keyWords) {
		for (var m : machines) {
			out.printf("%s  %s%s  (%s)%n", m.kid(), m.name(), m.thisMachine() ? "  <- denne maskina" : "", m.addedAt());
		}
		out.println("Kontrollord: " + String.join(" ", keyWords));
	}

	private final class Printer implements TryggUsb.Listener {

		private long lastPercent = -1;

		@Override
		public void driveChanged(DriveStatus s) {
			var text = switch (s.state()) {
				case NOT_TRYGGUSB -> "vanleg USB-eining utan TryggUSB";
				case UNKNOWN_MACHINE -> "USB-eining med TryggUSB, men denne maskina er ikkje godkjend";
				case LOCKED -> "låst";
				case BUSY -> "arbeider ...";
				case MOUNTED -> "open på " + s.mountPoint() + (s.readOnly() ? " (berre lesing)" : "");
				case NEEDS_ANSWER, ERROR -> s.problem().getMessage();
			};
			out.println("[" + s.volume().root() + "] " + text);
		}

		@Override
		public void driveRemoved(DriveStatus s) {
			out.println("[" + s.volume().root() + "] kopla frå");
		}

		@Override
		public void progress(DriveStatus s, long done, long total) {
			long percent = total == 0 ? 100 : 100 * done / total;
			if (percent != lastPercent) {
				lastPercent = percent;
				out.println("  " + percent + " %");
			}
		}
	}
}
