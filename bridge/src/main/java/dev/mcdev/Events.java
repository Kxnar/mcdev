package dev.mcdev;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Recent short-lived changes. Each kind has its own ring, so a burst of block changes cannot push out a screen. */
public final class Events {
	public static final List<String> KINDS = List.of("screen", "block", "pickup", "damage", "death", "chat", "sound");
	private static final int PER_KIND = 256;

	private record Event(long seq, String kind, JsonObject json) {
	}

	private static final class Ring {
		final ArrayDeque<Event> events = new ArrayDeque<>();
		long lastDropped;
	}

	private final Map<String, Ring> rings = new LinkedHashMap<>();
	private String session = newSession();
	private long seq;

	private static String newSession() {
		return HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
	}

	/** Starts a new world session. Cursors from the previous one stop being valid. */
	public synchronized void reset() {
		this.rings.clear();
		this.seq = 0;
		this.session = newSession();
	}

	public synchronized String session() {
		return this.session;
	}

	public synchronized void add(String kind, String side, long tick, JsonObject detail) {
		Ring ring = this.rings.computeIfAbsent(kind, k -> new Ring());
		JsonObject json = new JsonObject();
		json.addProperty("seq", ++this.seq);
		json.addProperty("type", kind);
		json.addProperty("side", side);
		json.addProperty("tick", tick);
		detail.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
		ring.events.addLast(new Event(this.seq, kind, json));
		if (ring.events.size() > PER_KIND) ring.lastDropped = ring.events.removeFirst().seq;
	}

	public synchronized String cursor() {
		return this.session + ":" + this.seq;
	}

	private long after(String cursor) {
		int colon = cursor.indexOf(':');
		try {
			if (colon < 0) throw new NumberFormatException();
			long after = Long.parseLong(cursor.substring(colon + 1));
			if (after < 0) throw new NumberFormatException();
			if (!cursor.substring(0, colon).equals(this.session) || after > this.seq) {
				JsonObject detail = new JsonObject();
				detail.addProperty("cursor", this.cursor());
				throw new Failure("stale_cursor", "this cursor belongs to an earlier world session", detail);
			}
			return after;
		} catch (NumberFormatException e) {
			throw Failure.badRequest("malformed event cursor");
		}
	}

	/** Events of a kind, or of several separated by commas, after the cursor, oldest first. With no cursor, the most recent ones. Any means all but sounds, of which there are too many. */
	public JsonObject read(String kind, String cursor, int limit) {
		return this.read(kind, event -> true, cursor, limit);
	}

	/** Sounds with this ID, or all if it is null. */
	public JsonObject sounds(String id, String cursor, int limit) {
		return this.read("sound", sound -> id == null || id.equals(sound.get("id").getAsString()), cursor, limit);
	}

	private synchronized JsonObject read(String kind, Predicate<JsonObject> wanted, String cursor, int limit) {
		List<String> kinds = List.of(kind.split(","));
		for (String one : kinds) if (!one.equals("any") && !KINDS.contains(one)) throw Failure.badRequest("unknown event type " + one + ", expected any, " + String.join(", ", KINDS));
		long after = cursor == null ? 0 : this.after(cursor);
		List<Event> found = new ArrayList<>();
		JsonArray dropped = new JsonArray();
		this.rings.forEach((name, ring) -> {
			if (!kinds.contains(name) && (name.equals("sound") || !kinds.contains("any"))) return;
			if (ring.lastDropped > after) dropped.add(name);
			for (Event event : ring.events) if (event.seq > after && wanted.test(event.json)) found.add(event);
		});
		found.sort(Comparator.comparingLong(Event::seq));
		boolean more = found.size() > limit;
		// Following a cursor must not skip anything, so continue from the oldest. A plain read wants the latest.
		List<Event> page = !more ? found : cursor == null ? found.subList(found.size() - limit, found.size()) : found.subList(0, limit);
		JsonArray events = new JsonArray();
		for (Event event : page) events.add(event.json);
		JsonObject out = new JsonObject();
		out.add("events", events);
		out.addProperty("cursor", cursor != null && more ? this.session + ":" + page.get(page.size() - 1).seq : this.cursor());
		if (more) out.addProperty("more", true);
		if (!dropped.isEmpty()) out.add("dropped", dropped);
		return out;
	}
}
