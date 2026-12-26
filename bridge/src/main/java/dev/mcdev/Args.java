package dev.mcdev;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

/** Typed, bounded access to request arguments. Rejects anything it does not recognise. */
public final class Args {
	private static final int HORIZONTAL_LIMIT = 30_000_000;
	private static final int TEXT_LIMIT = 32_767;

	private final JsonObject json;

	public Args(JsonObject json) {
		this.json = json;
	}

	public boolean has(String key) {
		return this.json.has(key) && !this.json.get(key).isJsonNull();
	}

	private JsonElement require(String key) {
		if (!this.has(key)) throw Failure.badRequest("missing " + key);
		return this.json.get(key);
	}

	public JsonElement element(String key) {
		return this.require(key);
	}

	public String string(String key) {
		JsonElement value = this.require(key);
		if (!value.isJsonPrimitive()) throw Failure.badRequest(key + " must be text");
		String text = value.getAsString();
		if (text.length() > TEXT_LIMIT) throw Failure.badRequest(key + " is longer than " + TEXT_LIMIT + " characters");
		return text;
	}

	public String string(String key, String fallback) {
		return this.has(key) ? this.string(key) : fallback;
	}

	public boolean flag(String key, boolean fallback) {
		if (!this.has(key)) return fallback;
		JsonElement value = this.require(key);
		if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw Failure.badRequest(key + " must be true or false");
		return value.getAsBoolean();
	}

	private static double number(String key, JsonElement value, double min, double max) {
		if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw Failure.badRequest(key + " must be a number");
		double number = value.getAsDouble();
		if (!Double.isFinite(number) || number < min || number > max) {
			throw Failure.badRequest(String.format(Locale.ROOT, "%s must be between %s and %s", key, plain(min), plain(max)));
		}
		return number;
	}

	private static String plain(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1e15 ? Long.toString((long) value) : Double.toString(value);
	}

	private static int whole(String key, JsonElement value, long min, long max) {
		double number = number(key, value, min, max);
		if (number != Math.rint(number)) throw Failure.badRequest(key + " must be a whole number");
		return (int) number;
	}

	public double number(String key, double min, double max) {
		return number(key, this.require(key), min, max);
	}

	public double number(String key, double min, double max, double fallback) {
		return this.has(key) ? this.number(key, min, max) : fallback;
	}

	public int integer(String key, int min, int max) {
		return whole(key, this.require(key), min, max);
	}

	public int integer(String key, int min, int max, int fallback) {
		return this.has(key) ? this.integer(key, min, max) : fallback;
	}

	public long revision() {
		if (!this.has("revision")) throw Failure.badRequest("screen actions need the revision returned by tree");
		return (long) number("revision", this.require("revision"), 0, 1L << 53);
	}

	private JsonArray array(String key, int size) {
		JsonElement value = this.require(key);
		if (!value.isJsonArray() || value.getAsJsonArray().size() != size) throw Failure.badRequest(key + " must be a list of " + size + " numbers");
		return value.getAsJsonArray();
	}

	public double[] numbers(String key, int size, double min, double max) {
		JsonArray array = this.array(key, size);
		double[] out = new double[size];
		for (int i = 0; i < size; i++) out[i] = number(key, array.get(i), min, max);
		return out;
	}

	public double[] position(String key) {
		double[] out = this.numbers(key, 3, -HORIZONTAL_LIMIT, HORIZONTAL_LIMIT);
		if (Math.abs(out[1]) > 20_000) throw Failure.badRequest(key + " height is out of range");
		return out;
	}

	public BlockPos pos(String key) {
		return pos(key, this.array(key, 3));
	}

	public List<BlockPos> positions(String key, int max) {
		JsonElement value = this.require(key);
		if (!value.isJsonArray() || value.getAsJsonArray().size() > max) throw Failure.badRequest(key + " must be a list of at most " + max + " positions");
		List<BlockPos> out = new ArrayList<>();
		for (JsonElement element : value.getAsJsonArray()) {
			if (!element.isJsonArray() || element.getAsJsonArray().size() != 3) throw Failure.badRequest(key + " must hold positions of 3 numbers");
			out.add(pos(key, element.getAsJsonArray()));
		}
		return out;
	}

	private static BlockPos pos(String key, JsonArray array) {
		return new BlockPos(
				whole(key, array.get(0), -HORIZONTAL_LIMIT, HORIZONTAL_LIMIT),
				whole(key, array.get(1), -20_000, 20_000),
				whole(key, array.get(2), -HORIZONTAL_LIMIT, HORIZONTAL_LIMIT));
	}

	public Identifier id(String key) {
		return parseId(key, this.string(key));
	}

	/** The IDs under ids, or the one under id. */
	public List<Identifier> idOrIds(int max) {
		if (!this.has("ids")) return List.of(this.id("id"));
		if (this.has("id")) throw Failure.badRequest("give id or ids, not both");
		JsonElement value = this.require("ids");
		if (!value.isJsonArray() || value.getAsJsonArray().isEmpty() || value.getAsJsonArray().size() > max) throw Failure.badRequest("ids must be a list of 1 to " + max + " IDs");
		Set<Identifier> out = new LinkedHashSet<>();
		for (JsonElement element : value.getAsJsonArray()) {
			if (!element.isJsonPrimitive()) throw Failure.badRequest("ids must be text");
			out.add(parseId("ids", element.getAsString()));
		}
		return List.copyOf(out);
	}

	public static Identifier parseId(String key, String text) {
		Identifier id = Identifier.tryParse(text);
		if (id == null) throw Failure.badRequest(key + " is not a valid ID: " + text);
		return id;
	}

	public <E extends Enum<E>> E choice(String key, Class<E> type, E fallback) {
		if (!this.has(key)) {
			if (fallback == null) throw Failure.badRequest("missing " + key);
			return fallback;
		}
		String text = this.string(key);
		for (E value : type.getEnumConstants()) {
			if (value.name().toLowerCase(Locale.ROOT).equals(text)) return value;
		}
		throw Failure.badRequest("unknown " + key + ": " + text);
	}

	/** Fails when the request names an argument this operation would silently ignore. */
	public void only(String... allowed) {
		Set<String> extra = new HashSet<>(this.json.keySet());
		extra.removeAll(Set.of("timeout_ms", "action", "target", "for", "view"));
		for (String key : allowed) extra.remove(key);
		if (!extra.isEmpty()) throw Failure.badRequest("not used here: " + String.join(", ", extra.stream().sorted().toList()));
	}
}
