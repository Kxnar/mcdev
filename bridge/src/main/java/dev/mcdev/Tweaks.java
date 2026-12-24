package dev.mcdev;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Values a mod chooses to expose while it is being developed. A mod lists a class under the
 * "mcdev:tweaks" entrypoint that is a Supplier of a list of maps, built only from JDK types so the
 * mod needs no dependency on this one. Keys: id, get (Supplier), set (Consumer), and optionally
 * min and max for numbers and thread, "server" by default or "client".
 */
public final class Tweaks {
	private static final class Tweak {
		String id;
		Supplier<Object> get;
		Consumer<Object> set;
		Class<?> type;
		double min = Double.NEGATIVE_INFINITY, max = Double.POSITIVE_INFINITY;
		boolean client;
		Object original;
		boolean changed;

		/** A dedicated server cannot reach a client's values. */
		boolean here() {
			return !this.client || Router.hasClient();
		}

		/** What can be said about it from anywhere. */
		JsonObject elsewhere() {
			JsonObject out = new JsonObject();
			out.addProperty("id", this.id);
			out.addProperty("thread", "client");
			out.addProperty("available", false);
			return out;
		}

		GameThread thread() {
			return this.client ? Router.clientThread() : World.THREAD;
		}

		JsonObject json() {
			JsonObject out = new JsonObject();
			out.addProperty("id", this.id);
			out.addProperty("type", this.type.getSimpleName().toLowerCase(java.util.Locale.ROOT));
			out.add("value", primitive(this.get.get()));
			if (Double.isFinite(this.min)) out.addProperty("min", this.min);
			if (Double.isFinite(this.max)) out.addProperty("max", this.max);
			out.addProperty("thread", this.client ? "client" : "server");
			if (this.changed) out.add("original", primitive(this.original));
			return out;
		}

		void restore() {
			if (!this.changed) return;
			this.set.accept(this.original);
			this.changed = false;
		}
	}

	private static Map<String, Tweak> tweaks;

	private Tweaks() {
	}

	private static JsonPrimitive primitive(Object value) {
		if (value instanceof Boolean flag) return new JsonPrimitive(flag);
		if (value instanceof Number number) return new JsonPrimitive(number);
		return new JsonPrimitive(value.toString());
	}

	@SuppressWarnings("unchecked")
	private static synchronized Map<String, Tweak> all() {
		if (tweaks != null) return tweaks;
		Map<String, Tweak> found = new LinkedHashMap<>();
		for (Supplier<?> source : FabricLoader.getInstance().getEntrypoints("mcdev:tweaks", Supplier.class)) {
			for (Map<String, Object> spec : (List<Map<String, Object>>) source.get()) {
				Tweak tweak = new Tweak();
				tweak.id = (String) spec.get("id");
				tweak.get = (Supplier<Object>) spec.get("get");
				tweak.set = (Consumer<Object>) spec.get("set");
				if (tweak.id == null || tweak.get == null || tweak.set == null) throw new Failure("invalid_tweak", "a tweak needs id, get and set: " + spec.keySet());
				tweak.type = tweak.get.get().getClass();
				if (!List.of(Boolean.class, Integer.class, Long.class, Float.class, Double.class, String.class).contains(tweak.type)) {
					throw new Failure("invalid_tweak", tweak.id + " has unsupported type " + tweak.type.getSimpleName());
				}
				if (spec.get("min") instanceof Number min) tweak.min = min.doubleValue();
				if (spec.get("max") instanceof Number max) tweak.max = max.doubleValue();
				tweak.client = "client".equals(spec.get("thread"));
				found.put(tweak.id, tweak);
			}
		}
		return tweaks = found;
	}

	private static Tweak find(String id) {
		Tweak tweak = all().get(id);
		if (tweak == null) throw new Failure("not_found", "no exposed value " + id);
		return tweak;
	}

	static JsonObject list(Call call) {
		JsonArray values = new JsonArray();
		for (Tweak tweak : all().values()) values.add(tweak.here() ? tweak.thread().run(call, tweak::json) : tweak.elsewhere());
		JsonObject out = new JsonObject();
		out.add("tweaks", values);
		return out;
	}

	private static Object convert(Tweak tweak, JsonElement json) {
		if (!json.isJsonPrimitive()) throw Failure.badRequest("value must be a number, text or true/false");
		JsonPrimitive value = json.getAsJsonPrimitive();
		if (tweak.type == String.class && value.isString()) return value.getAsString();
		if (tweak.type == Boolean.class && value.isBoolean()) return value.getAsBoolean();
		if (tweak.type != String.class && tweak.type != Boolean.class && value.isNumber()) {
			double number = value.getAsDouble();
			if (!(number >= tweak.min && number <= tweak.max)) throw Failure.badRequest(tweak.id + " must be between " + tweak.min + " and " + tweak.max);
			if (tweak.type == Float.class) return (float) number;
			if (tweak.type == Double.class) return number;
			if (number != Math.rint(number) || Math.abs(number) > 1L << 53) throw Failure.badRequest(tweak.id + " must be a whole number");
			return tweak.type == Integer.class ? (Object) Math.toIntExact((long) number) : (Object) (long) number;
		}
		throw Failure.badRequest(tweak.id + " takes a " + tweak.type.getSimpleName());
	}

	static JsonObject set(Call call) {
		if (!World.loaded()) throw GameThread.notReady("server");
		Tweak tweak = find(call.args.string("id"));
		Object value = convert(tweak, call.args.element("value"));
		return tweak.thread().run(call, () -> {
			if (!tweak.changed) {
				tweak.original = tweak.get.get();
				tweak.changed = true;
			}
			tweak.set.accept(value);
			if (!value.equals(tweak.get.get())) {
				tweak.restore();
				throw new Failure("not_applied", tweak.id + " did not keep the new value, the original was restored");
			}
			return tweak.json();
		});
	}

	static JsonObject reset(Call call) {
		List<Tweak> chosen = call.args.has("id") ? List.of(find(call.args.string("id"))) : List.copyOf(all().values());
		for (Tweak tweak : chosen) {
			if (!tweak.here() && !call.args.has("id")) continue;
			tweak.thread().run(call, () -> {
				tweak.restore();
				return true;
			});
		}
		return list(call);
	}

	/** Called on the owning thread when the world closes. */
	public static synchronized void restoreAll(boolean client) {
		if (tweaks == null) return;
		for (Tweak tweak : tweaks.values()) if (tweak.client == client) tweak.restore();
	}
}
