package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Proves that a database which accepts the connection and then says nothing cannot hold the boot.
 *
 * <p>This one has to run against the real driver. Asserting that the timeout property was handed
 * over only shows the handover; whether anything enforces it lives inside the driver, and that is
 * exactly the part a property assertion cannot see. So this class deliberately does not install the
 * recording driver that the other tests here use.
 *
 * <p>The context is started on its own thread and joined with a ceiling rather than timed around a
 * blocking call. Without the bound the boot does not return at all, and a stopwatch assertion would
 * hang the build instead of failing it.
 */
class AuthDatabaseBootTimeoutTest {

	/**
	 * The pool retries for five seconds and sleeps a second between attempts, and each attempt is
	 * itself bounded, so a failing boot is expected to give up in roughly eleven seconds at worst.
	 * Anything past this ceiling means nothing bounded the driver call.
	 *
	 * <p>Generously above that worst case on purpose. A passing run never waits for it, because the
	 * join returns as soon as the boot thread finishes; only a regression spends it.
	 */
	private static final long BOOT_CEILING_MILLIS = 30_000L;

	private ServerSocket blackhole;

	private final List<Socket> accepted = new CopyOnWriteArrayList<>();

	private final AtomicBoolean closing = new AtomicBoolean();

	@BeforeEach
	void startBlackhole() throws IOException {
		this.blackhole = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		Thread acceptor = new Thread(() -> {
			while (!this.closing.get()) {
				try {
					// Accept and then answer nothing at all. The client is left waiting for a
					// startup reply that never comes.
					this.accepted.add(this.blackhole.accept());
				}
				catch (IOException stopped) {
					return;
				}
			}
		}, "auth-db-blackhole");
		acceptor.setDaemon(true);
		acceptor.start();
	}

	@AfterEach
	void stopBlackhole() throws IOException {
		this.closing.set(true);
		this.blackhole.close();
		for (Socket socket : this.accepted) {
			socket.close();
		}
	}

	@Test
	void aSilentDatabaseCannotHoldTheBootIndefinitely() throws InterruptedException {
		AtomicBoolean finished = new AtomicBoolean();
		Thread boot = new Thread(() -> {
			new ApplicationContextRunner()
				.withUserConfiguration(AuthDatabaseBootstrapConfiguration.class)
				.withPropertyValues("spring.profiles.active=api", "pinpop.auth.enabled=true",
						"pinpop.auth.serving-enabled=true",
						"pinpop.auth.db.jdbc-url=jdbc:postgresql://127.0.0.1:"
								+ this.blackhole.getLocalPort() + "/pinpop",
						"pinpop.auth.db.username=pinpop_auth_runtime",
						"pinpop.auth.db.password=configured-password")
				.run(context -> assertThat(context).hasFailed());
			finished.set(true);
		}, "auth-db-boot");
		boot.setDaemon(true);
		boot.start();
		boot.join(BOOT_CEILING_MILLIS);

		assertThat(finished.get())
			.describedAs("the boot was still inside the driver's connect after %d ms, so nothing"
					+ " bounds an address that accepts the connection and then goes silent",
					BOOT_CEILING_MILLIS)
			.isTrue();
	}

}
