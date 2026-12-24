package dev.mcdev;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.util.profiling.metrics.MetricCategory;

/**
 * Times the sections Minecraft and mods already mark for its own profiler, on the client and server
 * threads, and writes them as a Chrome trace. Entities and block entities are marked by type.
 */
public final class Trace {
	private static final int EVENT_LIMIT = 2_000_000;
	/** Sections in which the game waits for the next tick or frame. They stay in the file, but are no cost. */
	private static final Set<String> WAITS = Set.of("nextTickWait", "frameLimiter", "yield");
	private static final Pattern TYPE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_.-]+");

	/** What one section did in total, under its full path. */
	private static final class Section {
		long calls, total, inner, longest;
	}

	/** One thread's sections. Only that thread writes it, and it is read after the trace has stopped. */
	private static final class Recorder implements ProfilerFiller {
		final String thread;
		final List<String> names = new ArrayList<>();
		long[] times = new long[1 << 14];
		int events;
		final Map<String, Section> sections = new HashMap<>();
		final long limit;
		final List<Object[]> open = new ArrayList<>();
		boolean truncated;
		long passes;

		Recorder(String thread, long limit) {
			this.thread = thread;
			this.limit = limit;
		}

		private boolean on() {
			return active != null && active.recorders.get(this.thread) == this;
		}

		@Override
		public void startTick() {
			// Sections left open belong to a pass that started before the trace did.
			this.open.clear();
			this.passes++;
			this.push(this.thread.equals("server") ? "tick" : "frame");
		}

		@Override
		public void endTick() {
			while (!this.open.isEmpty()) this.pop();
		}

		@Override
		public void push(String name) {
			if (this.passes == 0) return;
			String path = this.open.isEmpty() ? name : this.open.get(this.open.size() - 1)[0] + "/" + name;
			this.open.add(new Object[] {path, name, System.nanoTime(), 0L});
		}

		@Override
		public void push(Supplier<String> name) {
			this.push(name.get());
		}

		@Override
		public void pop() {
			if (this.open.isEmpty()) return;
			long now = System.nanoTime();
			Object[] section = this.open.remove(this.open.size() - 1);
			long start = (Long) section[2], took = now - start;
			if (!this.open.isEmpty()) {
				Object[] parent = this.open.get(this.open.size() - 1);
				parent[3] = (Long) parent[3] + took;
			}
			if (!this.on()) return;
			Section sum = this.sections.computeIfAbsent((String) section[0], path -> new Section());
			sum.calls++;
			sum.total += took;
			sum.inner += (Long) section[3];
			sum.longest = Math.max(sum.longest, took);
			if (this.events >= this.limit) {
				this.truncated = true;
				return;
			}
			if (this.events * 2 == this.times.length) this.times = java.util.Arrays.copyOf(this.times, this.times.length * 2);
			this.times[this.events * 2] = start;
			this.times[this.events * 2 + 1] = took;
			this.names.add((String) section[1]);
			this.events++;
		}

		@Override
		public void popPush(String name) {
			this.pop();
			this.push(name);
		}

		@Override
		public void popPush(Supplier<String> name) {
			this.pop();
			this.push(name.get());
		}

		@Override
		public void markForCharting(MetricCategory category) {
		}

		@Override
		public void incrementCounter(String name, int amount) {
		}

		@Override
		public void incrementCounter(Supplier<String> name, int amount) {
		}
	}

	private static final class Running {
		final long started = System.nanoTime();
		final Map<String, Recorder> recorders = new TreeMap<>();
	}

	private static volatile Running active;

	private Trace() {
	}

	public static boolean running() {
		return active != null;
	}

	/** Called where a thread sets up the profiler for one tick or frame. */
	public static ProfilerFiller wrap(String thread, ProfilerFiller original) {
		Running running = active;
		Recorder recorder = running == null ? null : running.recorders.get(thread);
		return recorder == null ? original : Mc.tee(original, recorder);
	}

	static JsonObject start(Call call) {
		synchronized (Trace.class) {
			if (active != null) throw new Failure("busy", "a trace is already running, stop it first");
			Running next = new Running();
			next.recorders.put("server", new Recorder("server", EVENT_LIMIT / 2));
			if (Router.hasClient()) next.recorders.put("client", new Recorder("client", EVENT_LIMIT / 2));
			active = next;
		}
		JsonObject out = new JsonObject();
		out.addProperty("tracing", true);
		return out;
	}

	static JsonObject stop(Call call) throws IOException {
		Running done;
		synchronized (Trace.class) {
			done = active;
			if (done == null) throw new Failure("not_tracing", "no trace is running, start one first");
			active = null;
		}
		double seconds = (System.nanoTime() - done.started) / 1e9;
		// Both threads must leave the pass they are in before their recordings are read.
		if (World.loaded()) World.THREAD.run(call, () -> true);
		if (Router.hasClient()) Router.clientThread().run(call, () -> true);
		int top = call.args.integer("limit", 1, 200, 15);
		Path directory = Bridge.runDirectory().resolve("traces");
		Files.createDirectories(directory);
		Path file = directory.resolve("trace-" + System.currentTimeMillis() + ".json");
		write(done, file);
		JsonObject out = new JsonObject();
		out.addProperty("file", file.toString());
		out.addProperty("seconds", World.round(seconds));
		for (Recorder recorder : done.recorders.values()) out.add(recorder.thread, summary(recorder, top));
		return out;
	}

	private static JsonObject summary(Recorder recorder, int top) {
		JsonObject out = new JsonObject();
		String unit = recorder.thread.equals("server") ? "ticks" : "frames";
		out.addProperty(unit, recorder.passes);
		if (recorder.truncated) out.addProperty("truncated", "the file has only the first " + recorder.limit + " sections, the totals have all");
		JsonArray sections = new JsonArray();
		recorder.sections.entrySet().stream()
				.filter(entry -> !WAITS.contains(entry.getKey().substring(entry.getKey().lastIndexOf('/') + 1)))
				.sorted(Comparator.comparingLong((Map.Entry<String, Section> entry) -> entry.getValue().inner - entry.getValue().total))
				.limit(top).forEach(entry -> sections.add(row("section", entry.getKey(), entry.getValue())));
		out.add("most_self_time", sections);
		// Minecraft names these sections after the type being ticked, and the namespace is the mod.
		Map<String, Section> types = new HashMap<>(), mods = new HashMap<>();
		recorder.sections.forEach((path, section) -> {
			// Only the outermost section of a type counts, because it already contains the ones inside.
			String name = path.substring(path.lastIndexOf('/', Math.max(0, path.indexOf(':'))) + 1);
			if (!TYPE.matcher(name).matches()) return;
			add(types, name, section);
			add(mods, name.substring(0, name.indexOf(':')), section);
		});
		out.add("by_type", ranked("type", types, top));
		out.add("by_namespace", ranked("namespace", mods, top));
		return out;
	}

	private static void add(Map<String, Section> into, String name, Section section) {
		Section sum = into.computeIfAbsent(name, key -> new Section());
		sum.calls += section.calls;
		sum.total += section.total;
		sum.inner += section.inner;
		sum.longest = Math.max(sum.longest, section.longest);
	}

	private static JsonArray ranked(String key, Map<String, Section> sums, int top) {
		JsonArray out = new JsonArray();
		Collection<Map.Entry<String, Section>> entries = sums.entrySet();
		entries.stream().sorted(Comparator.comparingLong(entry -> -entry.getValue().total)).limit(top).forEach(entry -> out.add(row(key, entry.getKey(), entry.getValue())));
		return out;
	}

	private static JsonObject row(String key, String name, Section section) {
		JsonObject out = new JsonObject();
		out.addProperty(key, name);
		out.addProperty("calls", section.calls);
		out.addProperty("total_ms", World.round(section.total / 1e6));
		out.addProperty("self_ms", World.round((section.total - section.inner) / 1e6));
		out.addProperty("longest_ms", World.round(section.longest / 1e6));
		return out;
	}

	private static void write(Running done, Path file) throws IOException {
		try (BufferedWriter out = Files.newBufferedWriter(file)) {
			out.write("{\"displayTimeUnit\":\"ms\",\"traceEvents\":[");
			int thread = 0;
			for (Recorder recorder : done.recorders.values()) {
				if (thread++ > 0) out.write(",");
				out.write("\n{\"ph\":\"M\",\"name\":\"thread_name\",\"pid\":1,\"tid\":" + thread + ",\"args\":{\"name\":\"" + recorder.thread + "\"}}");
				Map<String, String> quoted = new HashMap<>();
				for (int i = 0; i < recorder.events; i++) {
					String name = quoted.computeIfAbsent(recorder.names.get(i), text -> new JsonPrimitive(text).toString());
					out.write(",\n{\"ph\":\"X\",\"pid\":1,\"tid\":" + thread + ",\"name\":" + name);
					out.write(",\"ts\":" + (recorder.times[i * 2] - done.started) / 1000.0 + ",\"dur\":" + recorder.times[i * 2 + 1] / 1000.0 + "}");
				}
			}
			out.write("\n]}\n");
		}
	}
}
