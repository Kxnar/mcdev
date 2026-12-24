package dev.mcdev;

import java.util.Arrays;

import com.google.gson.JsonObject;

/** The most recent durations of something that repeats. Written by one thread, read by any. */
public final class Timings {
	private final long[] ring;
	private long count;

	public Timings(int size) {
		this.ring = new long[size];
	}

	public synchronized void add(long nanos) {
		this.ring[(int) (this.count++ % this.ring.length)] = nanos;
	}

	public synchronized void clear() {
		this.count = 0;
	}

	public synchronized long count() {
		return this.count;
	}

	/** The newest ones, at most this many, sorted. */
	private synchronized long[] newest(long limit) {
		int have = (int) Math.min(limit, Math.min(this.count, this.ring.length));
		long[] out = new long[have];
		for (int i = 0; i < have; i++) out[i] = this.ring[(int) ((this.count - 1 - i) % this.ring.length)];
		Arrays.sort(out);
		return out;
	}

	private static double at(long[] sorted, double share) {
		return World.round(sorted[(int) Math.min(sorted.length - 1, Math.ceil(share * sorted.length) - 1)] / 1e6);
	}

	/** Null when there is nothing to report. The limits, in milliseconds, count how many took longer. */
	public JsonObject summary(long newest, int... limits) {
		long[] sorted = this.newest(newest);
		if (sorted.length == 0) return null;
		JsonObject out = new JsonObject();
		out.addProperty("count", sorted.length);
		out.addProperty("min", World.round(sorted[0] / 1e6));
		out.addProperty("mean", World.round(Arrays.stream(sorted).average().orElse(0) / 1e6));
		out.addProperty("p50", at(sorted, 0.5));
		out.addProperty("p95", at(sorted, 0.95));
		out.addProperty("p99", at(sorted, 0.99));
		out.addProperty("max", World.round(sorted[sorted.length - 1] / 1e6));
		for (int limit : limits) out.addProperty("over_" + limit, Arrays.stream(sorted).filter(nanos -> nanos > limit * 1_000_000L).count());
		return out;
	}
}
