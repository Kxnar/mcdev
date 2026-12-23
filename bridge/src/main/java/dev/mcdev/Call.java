package dev.mcdev;

import java.util.concurrent.TimeUnit;

/** One request, running on its own virtual thread until it returns, times out or the caller goes away. */
public final class Call {
	public final String tool;
	public final Args args;
	private final long started = System.nanoTime();
	private final long deadline;
	private final Thread thread = Thread.currentThread();
	private boolean finished;
	private volatile boolean cancelled;

	public Call(String tool, Args args, long timeoutMs) {
		this.tool = tool;
		this.args = args;
		this.deadline = this.started + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
	}

	/** Called when the caller disconnects. Wakes the request so it can release what it holds. */
	public synchronized void cancel() {
		if (this.finished) return;
		this.cancelled = true;
		this.thread.interrupt();
	}

	/** The outcome is known, so a later hang-up must not disturb sending it. */
	public synchronized void finish() {
		this.finished = true;
	}

	public boolean cancelled() {
		return this.cancelled;
	}

	public long remainingNanos() {
		return this.deadline - System.nanoTime();
	}

	public long elapsedMs() {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - this.started);
	}
}
