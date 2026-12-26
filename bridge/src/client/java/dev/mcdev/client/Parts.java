package dev.mcdev.client;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcdev.Failure;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.client.gui.screens.Screen;

/**
 * Names for what a mod draws itself, such as an energy bar, which Minecraft knows nothing about. A mod
 * lists a class under the "mcdev:tree" entrypoint that is a Function from the open screen, or null for
 * the HUD, to a list of maps. It uses only JDK types, so the mod needs no dependency on this one.
 * Keys: id, and optionally role, text, value, max, active and bounds, an int[] of x, y, width and
 * height in GUI coordinates. Client thread only.
 */
final class Parts {
	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:/-]{1,64}");
	private static final Set<String> KEYS = Set.of("id", "role", "text", "value", "max", "active", "bounds");
	private static final int LIMIT = 256, TEXT_LIMIT = 1000;

	private Parts() {
	}

	/** Adds "parts" to a tree. One mod's mistake is reported beside the parts of the others. */
	static void add(JsonObject tree, Screen screen) {
		JsonArray parts = new JsonArray(), errors = new JsonArray();
		Set<String> seen = new HashSet<>();
		for (EntrypointContainer<?> source : FabricLoader.getInstance().getEntrypointContainers("mcdev:tree", Object.class)) {
			String mod = source.getProvider().getMetadata().getId();
			try {
				if (!(source.getEntrypoint() instanceof Function<?, ?> function)) throw new IllegalArgumentException("the mcdev:tree entrypoint must be a java.util.function.Function");
				List<JsonObject> found = read(function, screen, seen);
				if (parts.size() + found.size() > LIMIT) throw new IllegalArgumentException("more than " + LIMIT + " parts");
				found.forEach(part -> {
					seen.add(part.get("id").getAsString());
					parts.add(part);
				});
			} catch (Exception | LinkageError e) {
				JsonObject error = new JsonObject();
				error.addProperty("mod", mod);
				Throwable cause = e;
				while (cause.getCause() != null) cause = cause.getCause();
				error.addProperty("error", e instanceof IllegalArgumentException ? e.getMessage() : cause.toString());
				errors.add(error);
			}
		}
		if (!parts.isEmpty()) tree.add("parts", parts);
		if (!errors.isEmpty()) tree.add("part_errors", errors);
	}

	@SuppressWarnings("unchecked")
	private static List<JsonObject> read(Function<?, ?> source, Screen screen, Set<String> taken) {
		Object result = ((Function<Object, Object>) source).apply(screen);
		if (result == null) return List.of();
		if (!(result instanceof List<?> list)) throw new IllegalArgumentException("expected a list of parts");
		Set<String> own = new HashSet<>();
		return list.stream().map(item -> {
			if (!(item instanceof Map<?, ?> spec)) throw new IllegalArgumentException("each part must be a map");
			JsonObject part = part(spec);
			String id = part.get("id").getAsString();
			if (taken.contains(id) || !own.add(id)) throw new IllegalArgumentException("two parts are called " + id);
			return part;
		}).toList();
	}

	private static JsonObject part(Map<?, ?> spec) {
		if (!(spec.get("id") instanceof String id) || !ID.matcher(id).matches()) throw new IllegalArgumentException("a part needs an id of 1 to 64 letters, digits or _ . : / -");
		for (Object key : spec.keySet()) if (!KEYS.contains(key)) throw new IllegalArgumentException(id + " has an unknown key " + key);
		JsonObject out = new JsonObject();
		out.addProperty("id", id);
		for (String key : List.of("role", "text", "value", "max")) {
			Object value = spec.get(key);
			if (value == null) continue;
			if (value instanceof Number number && Double.isFinite(number.doubleValue())) out.addProperty(key, number);
			else if (value instanceof Boolean flag) out.addProperty(key, flag);
			else if (value instanceof String text && text.length() <= TEXT_LIMIT) out.addProperty(key, text);
			else throw new IllegalArgumentException(id + "." + key + " must be a finite number, true/false or text up to " + TEXT_LIMIT + " characters");
		}
		Object active = spec.get("active");
		if (active != null && !(active instanceof Boolean)) throw new IllegalArgumentException(id + ".active must be true or false");
		if (Boolean.FALSE.equals(active)) out.addProperty("active", false);
		if (spec.get("bounds") != null) {
			if (!(spec.get("bounds") instanceof int[] box) || box.length != 4 || box[2] <= 0 || box[3] <= 0) {
				throw new IllegalArgumentException(id + ".bounds must be an int[] of x, y, width and height");
			}
			JsonArray bounds = new JsonArray();
			for (int value : box) bounds.add(value);
			out.add("bounds", bounds);
		}
		return out;
	}

	/** The last part drawn over this point, or null. */
	static String at(Screen screen, double x, double y) {
		JsonObject now = new JsonObject();
		add(now, screen);
		String found = null;
		if (now.has("parts")) {
			for (var element : now.getAsJsonArray("parts")) {
				JsonObject part = element.getAsJsonObject();
				if (!part.has("bounds")) continue;
				JsonArray box = part.getAsJsonArray("bounds");
				double left = box.get(0).getAsInt(), top = box.get(1).getAsInt();
				if (x >= left && x < left + box.get(2).getAsInt() && y >= top && y < top + box.get(3).getAsInt()) found = part.get("id").getAsString();
			}
		}
		return found;
	}

	/** Reads the parts again, because one may have moved since the caller saw it. */
	static double[] centre(Screen screen, String id) {
		JsonObject now = new JsonObject();
		add(now, screen);
		if (now.has("parts")) {
			for (var element : now.getAsJsonArray("parts")) {
				JsonObject part = element.getAsJsonObject();
				if (!part.get("id").getAsString().equals(id)) continue;
				if (part.has("active")) throw new Failure("inactive", "part " + id + " is not active");
				if (!part.has("bounds")) throw new Failure("no_bounds", "part " + id + " has no bounds, click coordinates instead");
				JsonArray box = part.getAsJsonArray("bounds");
				return new double[] {box.get(0).getAsInt() + box.get(2).getAsInt() / 2.0, box.get(1).getAsInt() + box.get(3).getAsInt() / 2.0};
			}
		}
		throw new Failure("not_found", "this screen has no part " + id, now.has("part_errors") ? now : null);
	}
}
