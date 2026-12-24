package dev.mcdev;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * Hands work from request threads to one game thread, either as soon as it is free or at a
 * boundary: the end of a tick or a frame. The game thread never waits for a request.
 */
public final class GameThread {
	private static final int NEW = 0, STARTED = 1, DROPPED = 2;

	/** Returns null to be asked again at the next boundary. */
	public interface Probe<T> extends Callable<T> {
	}

	private static final class Job<T> {
		final Callable<T> body;
		final CompletableFuture<T> result = new CompletableFuture<>();
		final AtomicInteger state = new AtomicInteger(NEW);

		Job(Callable<T> body) {
			this.body = body;
		}

		/** Runs the body unless the caller already gave up. Null keeps a probe waiting. */
		void run(boolean probe) {
			if (!this.state.compareAndSet(NEW, STARTED)) return;
			try {
				T value = this.body.call();
				if (probe && value == null) {
					this.state.set(NEW);
				} else {
					this.result.complete(value);
				}
			} catch (Throwable t) {
				this.result.completeExceptionally(t);
			}
		}
	}

	private final Supplier<Executor> executor;
	private final String name;
	private final List<Job<?>> waiting = new ArrayList<>();
	/** Handed over but not finished. The client forgets such work when it leaves a world. */
	private final List<Job<?>> posted = new ArrayList<>();

	public GameThread(String name, Supplier<Executor> executor) {
		this.name = name;
		this.executor = executor;
	}

	/** Starts a thread that never keeps the game open. */
	public static Thread start(String name, Runnable body) {
		Thread thread = new Thread(body, name);
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	/** Runs the body on the game thread between ticks. */
	public <T> T run(Call call, Callable<T> body) {
		Executor target = this.executor.get();
		if (target == null) throw notReady(this.name);
		Job<T> job = new Job<>(body);
		synchronized (this.waiting) {
			this.posted.add(job);
		}
		try {
			target.execute(() -> job.run(false));
			return this.finish(call, job, () -> "the " + this.name + " thread did not respond");
		} finally {
			synchronized (this.waiting) {
				this.posted.remove(job);
			}
		}
	}

	/** Runs the body even though the caller is gone or out of time. Used to release what a request holds. */
	public void cleanUp(Runnable body) {
		Executor target = this.executor.get();
		if (target == null) return;
		CompletableFuture<Void> done = new CompletableFuture<>();
		target.execute(() -> {
			try {
				body.run();
			} finally {
				done.complete(null);
			}
		});
		boolean interrupted = Thread.interrupted();
		try {
			done.get(5, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			interrupted = true;
		} catch (ExecutionException | TimeoutException e) {
			Bridge.LOGGER.warn("{} thread did not finish cleaning up", this.name);
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	/** Asks the probe at each boundary until it returns a value. */
	public <T> T await(Call call, Supplier<String> pending, Probe<T> probe) {
		Job<T> job = new Job<>(probe);
		synchronized (this.waiting) {
			this.waiting.add(job);
		}
		try {
			return this.finish(call, job, pending);
		} finally {
			synchronized (this.waiting) {
				this.waiting.remove(job);
			}
		}
	}

	/** Waits for this many boundaries. */
	public void next(Call call, int count) {
		int[] left = {count};
		this.await(call, () -> this.name + " stopped advancing", () -> --left[0] <= 0 ? Boolean.TRUE : null);
	}

	/** Whether anything waits for a boundary. */
	public boolean awaited() {
		synchronized (this.waiting) {
			return !this.waiting.isEmpty();
		}
	}

	/** Called on the game thread at each boundary. */
	public void boundary() {
		List<Job<?>> due;
		synchronized (this.waiting) {
			if (this.waiting.isEmpty()) return;
			due = List.copyOf(this.waiting);
		}
		for (Job<?> job : due) job.run(true);
	}

	/** Ends everything still waiting, for example because the world closed. */
	public void failAll(Failure failure) {
		List<Job<?>> due;
		synchronized (this.waiting) {
			due = new ArrayList<>(this.waiting);
			due.addAll(this.posted);
			this.waiting.clear();
		}
		for (Job<?> job : due) {
			if (job.state.compareAndSet(NEW, DROPPED)) job.result.completeExceptionally(failure);
		}
	}

	private <T> T finish(Call call, Job<T> job, Supplier<String> pending) {
		try {
			return job.result.get(Math.max(0, call.remainingNanos()), TimeUnit.NANOSECONDS);
		} catch (ExecutionException e) {
			throw unwrap(e);
		} catch (TimeoutException | InterruptedException e) {
			// The body may be running right now. Its outcome is known in a moment, so prefer that.
			long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
			while (!job.state.compareAndSet(NEW, DROPPED)) {
				if (job.result.isDone()) {
					if (e instanceof InterruptedException) throw cancelled();
					try {
						return job.result.get();
					} catch (ExecutionException failed) {
						throw unwrap(failed);
					} catch (InterruptedException impossible) {
						throw cancelled();
					}
				}
				if (System.nanoTime() > until) {
					throw new Failure("uncertain", "the " + this.name + " thread was still working when the request ended, so the action may have happened");
				}
				LockSupport.parkNanos(200_000);
			}
			if (e instanceof InterruptedException) throw cancelled();
			throw new Failure("timeout", pending.get());
		}
	}

	private static Failure cancelled() {
		return new Failure("cancelled", "the caller disconnected");
	}

	public static Failure notReady(String what) {
		return new Failure("not_ready", what.equals("server") ? "the test world is not loaded" : what + " is not available yet");
	}

	private static RuntimeException unwrap(ExecutionException e) {
		if (e.getCause() instanceof RuntimeException runtime) return runtime;
		return new RuntimeException(e.getCause());
	}
}
