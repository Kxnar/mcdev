package dev.mcdev;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Keeps the process alive just long enough to deliver the reply to a stop request. */
final class Shutdown {
	private static final CountDownLatch SENT = new CountDownLatch(1);
	private static Call expected;

	private Shutdown() {
	}

	static synchronized void expectReply(Call stop) {
		if (expected != null) return;
		expected = stop;
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				SENT.await(2, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
		}, "mcdev stop reply"));
	}

	static synchronized void replySent(Call call) {
		if (call == expected) SENT.countDown();
	}
}
