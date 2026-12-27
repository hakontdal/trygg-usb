// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.app;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Sørgjer for at berre eitt program køyrer per brukar. Ein ny start ber det som køyrer om å visa vindauget.
 * Signalet går gjennom ein lokal Unix-socket i mappa til brukaren, ikkje gjennom nettverket, og har ikkje noko innhald.
 */
final class SingleInstance implements AutoCloseable {

	private final FileChannel lockChannel;
	private final FileLock lock;
	private final Path socket;
	private ServerSocketChannel server;

	private SingleInstance(FileChannel lockChannel, FileLock lock, Path socket) {
		this.lockChannel = lockChannel;
		this.lock = lock;
		this.socket = socket;
	}

	/** @return {@code null} når programmet alt køyrer. Då er det bede om å visa vindauget. */
	static SingleInstance acquire(Path stateDirectory) throws IOException {
		Files.createDirectories(stateDirectory);
		Path socket = stateDirectory.resolve("app.sock");
		var channel = FileChannel.open(stateDirectory.resolve("app.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
		FileLock lock;
		try {
			lock = channel.tryLock();
		} catch (OverlappingFileLockException e) {
			lock = null;
		}
		if (lock != null) {
			return new SingleInstance(channel, lock, socket);
		}
		channel.close();
		try (var client = SocketChannel.open(StandardProtocolFamily.UNIX)) {
			client.connect(UnixDomainSocketAddress.of(socket));
		} catch (IOException e) {
			// Det andre programmet er på veg opp eller ned. Det er ikkje noko meir å gjera her.
		}
		return null;
	}

	/** Lyttar etter nye startar. Feilar det, verkar resten av programmet likevel. */
	void listen(Runnable onSecondStart) {
		try {
			Files.deleteIfExists(socket); // Me har låsen, så ein gammal socket er til overs etter ein krasj.
			server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
			server.bind(UnixDomainSocketAddress.of(socket));
		} catch (IOException | UnsupportedOperationException e) {
			System.getLogger("tryggusb").log(System.Logger.Level.WARNING, "Kan ikkje ta imot signal om ny start");
			return;
		}
		Thread.ofPlatform().daemon().name("ny-start").start(() -> {
			while (server.isOpen()) {
				try (var ignored = server.accept()) {
					onSecondStart.run();
				} catch (IOException e) {
					return;
				}
			}
		});
	}

	@Override
	public void close() {
		try {
			if (server != null) {
				server.close();
				Files.deleteIfExists(socket);
			}
			lock.release();
			lockChannel.close();
		} catch (IOException e) {
			// Operativsystemet slepp låsen når programmet er ute.
		}
	}
}
