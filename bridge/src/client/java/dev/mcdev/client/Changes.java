package dev.mcdev.client;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcdev.Bridge;
import dev.mcdev.Failure;
import dev.mcdev.Mc;
import dev.mcdev.Reads;
import dev.mcdev.World;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** What an input did, as far as the game's own data shows it: a picture taken before it and compared after. Client thread only. */
final class Changes {
	private static final int EVENT_LIMIT = 10, LIST_LIMIT = 20;

	private final Screen screen = ClientMc.screen();
	private final JsonObject described = Screens.describe(this.screen);
	private final List<ItemStack> items;
	private final ItemStack carried;
	private final int selected;
	private final JsonArray widgets, parts;
	private final String cursor = Bridge.EVENTS.cursor();

	Changes() {
		LocalPlayer player = Minecraft.getInstance().player;
		this.items = items(this.screen, player);
		this.carried = carried(this.screen);
		this.selected = player == null ? -1 : Mc.selectedSlot(player);
		this.widgets = Screens.widgets(this.screen);
		this.parts = parts(this.screen);
	}

	/** Of the open container if there is one, otherwise of the player. */
	private static List<ItemStack> items(Screen screen, LocalPlayer player) {
		List<ItemStack> out = new ArrayList<>();
		if (screen instanceof AbstractContainerScreen<?> container) {
			for (Slot slot : container.getMenu().slots) out.add(slot.getItem().copy());
		} else if (player != null) {
			Inventory inventory = player.getInventory();
			for (int i = 0; i < inventory.getContainerSize(); i++) out.add(inventory.getItem(i).copy());
		}
		return out;
	}

	private static ItemStack carried(Screen screen) {
		return screen instanceof AbstractContainerScreen<?> container ? container.getMenu().getCarried().copy() : ItemStack.EMPTY;
	}

	private static JsonArray parts(Screen screen) {
		JsonObject out = new JsonObject();
		Parts.add(out, screen);
		return out.has("parts") ? out.getAsJsonArray("parts") : new JsonArray();
	}

	private static JsonObject change(JsonElement from, JsonElement to) {
		JsonObject out = new JsonObject();
		out.add("from", from);
		out.add("to", to);
		return out;
	}

	private static JsonObject change(ItemStack from, ItemStack to) {
		var registries = Minecraft.getInstance().level.registryAccess();
		return change(Reads.item(registries, from), Reads.item(registries, to));
	}

	/** Entries that differ, with only the fields that do. */
	private static JsonArray compare(JsonArray before, JsonArray after) {
		JsonArray out = new JsonArray();
		for (int i = 0; i < before.size() && out.size() < LIST_LIMIT; i++) {
			JsonObject was = before.get(i).getAsJsonObject(), is = after.get(i).getAsJsonObject();
			if (was.equals(is)) continue;
			JsonObject from = new JsonObject(), to = new JsonObject(), entry = new JsonObject();
			was.entrySet().stream().filter(field -> !field.getValue().equals(is.get(field.getKey()))).forEach(field -> from.add(field.getKey(), field.getValue()));
			is.entrySet().stream().filter(field -> !field.getValue().equals(was.get(field.getKey()))).forEach(field -> to.add(field.getKey(), field.getValue()));
			entry.add("id", is.has("id") ? is.get("id") : new JsonPrimitive(i));
			if (is.has("label") && !to.has("label")) entry.add("label", is.get("label"));
			entry.add("from", from);
			entry.add("to", to);
			out.add(entry);
		}
		return out;
	}

	/** Null if nothing did. */
	JsonObject since() {
		JsonObject out = new JsonObject();
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || !World.loaded()) {
			out.addProperty("world", "closed");
			return out;
		}
		Screen now = ClientMc.screen();
		if (now != this.screen) out.add("screen", change(this.described, Screens.describe(now)));
		int selected = Mc.selectedSlot(player);
		if (selected != this.selected) out.add("selected_slot", change(new JsonPrimitive(this.selected), new JsonPrimitive(selected)));

		// Slot numbers mean something else in another screen.
		boolean container = now instanceof AbstractContainerScreen<?>;
		List<ItemStack> items = items(now, player);
		if (now == this.screen || !container && !(this.screen instanceof AbstractContainerScreen<?>)) {
			JsonArray slots = new JsonArray();
			for (int i = 0; i < Math.min(items.size(), this.items.size()) && slots.size() < LIST_LIMIT; i++) {
				if (ItemStack.matches(items.get(i), this.items.get(i))) continue;
				JsonObject slot = change(this.items.get(i), items.get(i));
				slot.addProperty("slot", i);
				slots.add(slot);
			}
			if (!slots.isEmpty()) out.add(container ? "slots" : "inventory", slots);
		}
		ItemStack carried = carried(now);
		if (!ItemStack.matches(carried, this.carried)) out.add("carried", change(this.carried, carried));

		if (now == this.screen) {
			JsonArray widgets = Screens.widgets(now), parts = parts(now);
			if (widgets.size() != this.widgets.size()) {
				out.add("widget_count", change(new JsonPrimitive(this.widgets.size()), new JsonPrimitive(widgets.size())));
			} else if (!widgets.equals(this.widgets)) {
				out.add("widgets", compare(this.widgets, widgets));
			}
			if (parts.size() != this.parts.size()) {
				out.add("part_count", change(new JsonPrimitive(this.parts.size()), new JsonPrimitive(parts.size())));
			} else if (!parts.equals(this.parts)) {
				out.add("parts", compare(this.parts, parts));
			}
		}
		this.events(out);
		return out.size() == 0 ? null : out;
	}

	private void events(JsonObject out) {
		JsonArray events = new JsonArray();
		int more = 0;
		try {
			for (JsonElement event : Bridge.EVENTS.read("any", this.cursor, 1000).getAsJsonArray("events")) {
				// A new screen is already named above.
				if (event.getAsJsonObject().get("type").getAsString().equals("screen")) continue;
				if (events.size() < EVENT_LIMIT) events.add(event);
				else more++;
			}
		} catch (Failure otherSession) {
			return;
		}
		if (!events.isEmpty()) out.add("events", events);
		if (more > 0) out.addProperty("more_events", more);
	}
}
