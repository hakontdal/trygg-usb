// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.mac;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Køyrer systemprogram med full sti og tidsgrense. Testane byter det ut. */
@FunctionalInterface
interface Commands {

	record Result(int exitCode, byte[] stdout, String stderr) {
	}

	/** @param stdin blir send til programmet, eller {@code null} */
	Result run(byte[] stdin, List<String> command) throws IOException;

	static Commands system(long timeoutSeconds) {
		return (stdin, command) -> {
			if (!command.getFirst().startsWith("/")) {
				throw new IOException("Hjelpeprogram må startast med full sti");
			}
			Process process = new ProcessBuilder(command).start();
			var out = new ByteArrayOutputStream();
			var err = new ByteArrayOutputStream();
			Thread outReader = drain(process.getInputStream(), out);
			Thread errReader = drain(process.getErrorStream(), err);
			try {
				try (var in = process.getOutputStream()) {
					if (stdin != null) {
						in.write(stdin);
					}
				} catch (IOException e) {
					// Programmet kan avslutta før det har lese alt. Då seier exitkoden kva som skjedde.
				}
				if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
					throw new IOException(name(command) + " svara ikkje innan " + timeoutSeconds + " sekund");
				}
				outReader.join(2000);
				errReader.join(2000);
				synchronized (out) {
					synchronized (err) {
						return new Result(process.exitValue(), out.toByteArray(), err.toString(java.nio.charset.StandardCharsets.UTF_8));
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Avbroten medan " + name(command) + " køyrde", e);
			} finally {
				process.destroyForcibly();
			}
		};
	}

	private static String name(List<String> command) {
		String path = command.getFirst();
		return path.substring(path.lastIndexOf('/') + 1);
	}

	private static Thread drain(InputStream from, ByteArrayOutputStream to) {
		return Thread.ofVirtual().start(() -> {
			byte[] buffer = new byte[8192];
			try (from) {
				for (int n; (n = from.read(buffer)) > 0; ) {
					synchronized (to) {
						to.write(buffer, 0, n);
					}
				}
			} catch (IOException e) {
				// straumen blir lukka når prosessen blir stoppa
			}
		});
	}
}
