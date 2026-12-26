package dev.mcdev.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcdev.Bridge;
import dev.mcdev.Call;
import dev.mcdev.Failure;
import dev.mcdev.Reads;
import dev.mcdev.World;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTextTooltip;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

/** The open screen as data. The revision changes whenever its layout may have. Client thread only. */
public final class Screens {
	private static long revision;
	private static List<List<String>> drawing = new ArrayList<>(), drawn = List.of();
	/** What the widget IDs in the last tree meant. */
	private static List<GuiEventListener> listed = List.of();
	private static long listedAt = -1;

	private Screens() {
	}

	// Hooks.

	public static void changed() {
		revision++;
	}

	public static void opened(Screen before, Screen after) {
		if (!Bridge.ACTIVE || before == after) return;
		revision++;
		if (!World.loaded()) return;
		JsonObject detail = new JsonObject();
		detail.add("from", describe(before));
		detail.add("to", describe(after));
		detail.addProperty("revision", revision);
		Minecraft minecraft = Minecraft.getInstance();
		Bridge.EVENTS.add("screen", "client", minecraft.level == null ? -1 : minecraft.level.getGameTime(), detail);
	}

	/** Text the player sees that is not part of a screen. */
	public static void message(String place, Component text) {
		Minecraft minecraft = Minecraft.getInstance();
		if (!Bridge.ACTIVE || !World.loaded() || text == null || !minecraft.isSameThread()) return;
		JsonObject detail = new JsonObject();
		detail.addProperty("place", place);
		detail.addProperty("text", text.getString());
		Bridge.EVENTS.add("chat", "client", minecraft.level == null ? -1 : minecraft.level.getGameTime(), detail);
	}

	public static void tooltip(List<ClientTooltipComponent> lines) {
		List<String> text = new ArrayList<>();
		for (ClientTooltipComponent line : lines) {
			if (line instanceof ClientTextTooltip plain) {
				StringBuilder out = new StringBuilder();
				plain.text.accept((index, style, point) -> {
					out.appendCodePoint(point);
					return true;
				});
				text.add(out.toString());
			} else {
				text.add("<" + line.getClass().getSimpleName() + ">");
			}
		}
		drawing.add(text);
	}

	/** Where the open container was last drawn. The recipe book slides it aside. */
	private static long drawnAt;

	static void endFrame() {
		if (ClientMc.screen() instanceof AbstractContainerScreen<?> container) {
			long at = (long) container.leftPos << 32 | container.topPos & 0xFFFFFFFFL;
			if (at != drawnAt) revision++;
			drawnAt = at;
		}
		drawn = drawing;
		drawing = new ArrayList<>();
	}

	// Reads.

	static long revision() {
		return revision;
	}

	private static String menuType(Screen screen) {
		if (!(screen instanceof AbstractContainerScreen<?> container)) return null;
		try {
			return BuiltInRegistries.MENU.getKey(container.getMenu().getType()).toString();
		} catch (UnsupportedOperationException e) {
			// The player's own inventory has no type.
			return null;
		}
	}

	static JsonObject describe(Screen screen) {
		JsonObject out = new JsonObject();
		if (screen == null) {
			out.addProperty("class", "none");
			return out;
		}
		out.addProperty("class", screen.getClass().getName());
		out.addProperty("title", screen.getTitle().getString());
		String type = menuType(screen);
		if (type != null) out.addProperty("type", type);
		return out;
	}

	private static boolean matches(Screen screen, String wanted) {
		if (wanted.equals("none")) return screen == null;
		if (screen == null) return false;
		String type = menuType(screen);
		return type != null && (wanted.equals(type) || ("minecraft:" + wanted).equals(type))
				|| wanted.equals(screen.getTitle().getString())
				|| wanted.equals(screen.getClass().getName())
				|| wanted.equals(screen.getClass().getSimpleName());
	}

	static JsonObject await(Call call) {
		String wanted = call.args.string("screen");
		String[] last = {"unknown"};
		return ClientBridge.TICK.await(call, () -> wanted + " did not open, the current screen is " + last[0], () -> {
			Screen screen = ClientMc.screen();
			if (!matches(screen, wanted)) {
				last[0] = describe(screen).toString();
				return null;
			}
			JsonObject out = new JsonObject();
			out.add("screen", describe(screen));
			out.addProperty("revision", revision);
			return out;
		});
	}

	/** Refuses to act on a screen the caller has not seen. */
	static Screen require(long seen) {
		Screen screen = ClientMc.screen();
		if (screen == null) throw new Failure("no_screen", "no screen is open");
		requireRevision(seen);
		return screen;
	}

	static void requireRevision(long seen) {
		if (seen == revision) return;
		JsonObject detail = new JsonObject();
		detail.addProperty("revision", revision);
		detail.add("screen", describe(ClientMc.screen()));
		throw new Failure("stale_revision", "the screen changed since revision " + seen + ", read tree again", detail);
	}

	private interface Visitor {
		void visit(GuiEventListener widget, int depth);
	}

	private static void walk(List<? extends GuiEventListener> widgets, int depth, Visitor visitor) {
		for (GuiEventListener widget : widgets) {
			visitor.visit(widget, depth);
			if (widget instanceof ContainerEventHandler container && !ClientMc.isSlotWidget(widget)) walk(container.children(), depth + 1, visitor);
		}
	}

	/** Whether the screen offers a choice, with nothing drawn over it. */
	static boolean hasButtons() {
		Minecraft minecraft = Minecraft.getInstance();
		Screen screen = ClientMc.screen();
		if (screen == null || ClientMc.overlay() != null) return false;
		boolean[] found = {false};
		walk(screen.children(), 0, (widget, depth) -> found[0] |= widget instanceof AbstractButton button && button.isActive());
		return found[0];
	}

	static double[] slotCentre(Screen screen, int id) {
		for (ClientMc.SlotBox slot : ClientMc.slots(screen)) {
			if (slot.slot().index != id) continue;
			if (!slot.slot().isActive()) throw new Failure("inactive", "slot " + id + " is not active");
			return new double[] {slot.x() + slot.width() / 2.0, slot.y() + slot.height() / 2.0};
		}
		throw new Failure("not_found", "this screen has no slot " + id);
	}

	static double[] widgetCentre(Screen screen, int id) {
		if (listedAt != revision) throw new Failure("stale_revision", "read tree again before using widget IDs");
		if (id < 0 || id >= listed.size()) throw new Failure("not_found", "this screen has no widget " + id);
		GuiEventListener wanted = listed.get(id);
		boolean[] present = {false};
		walk(screen.children(), 0, (widget, depth) -> present[0] |= widget == wanted);
		if (!present[0]) throw new Failure("stale_revision", "widget " + id + " is gone, read tree again");
		if (wanted instanceof AbstractWidget widget && (!ClientMc.visible(widget) || !widget.isActive())) throw new Failure("inactive", "widget " + id + " is disabled or hidden");
		ScreenRectangle box = wanted.getRectangle();
		if (box.width() <= 0 || box.height() <= 0) throw new Failure("no_bounds", "widget " + id + " has no bounds, click its coordinates instead");
		return new double[] {box.left() + box.width() / 2.0, box.top() + box.height() / 2.0};
	}

	private static JsonArray bounds(ScreenRectangle box) {
		JsonArray out = new JsonArray();
		for (int value : new int[] {box.left(), box.top(), box.width(), box.height()}) out.add(value);
		return out;
	}

	private static JsonObject widget(GuiEventListener widget) {
		JsonObject out = new JsonObject();
		String name = widget.getClass().getSimpleName();
		out.addProperty("class", name.isEmpty() ? widget.getClass().getName() : name);
		if (widget instanceof AbstractWidget known) {
			out.addProperty("label", known.getMessage().getString());
			if (!ClientMc.visible(known)) out.addProperty("visible", false);
			if (!known.isActive()) out.addProperty("active", false);
			if (known.isHovered()) out.addProperty("hovered", true);
		} else if (widget instanceof ObjectSelectionList.Entry<?> entry) {
			out.addProperty("label", entry.getNarration().getString());
		}
		if (widget instanceof EditBox box) out.addProperty("value", box.getValue());
		if (widget instanceof Checkbox box) out.addProperty("checked", box.selected());
		if (widget.isFocused()) out.addProperty("focused", true);
		ScreenRectangle box = widget.getRectangle();
		if (box.width() > 0 && box.height() > 0) out.add("bounds", bounds(box));
		return out;
	}

	/** The widgets in tree's order, without what only follows the pointer. Leaves tree's IDs alone. */
	static JsonArray widgets(Screen screen) {
		JsonArray out = new JsonArray();
		if (screen == null) return out;
		walk(screen.children(), 0, (widget, depth) -> {
			if (ClientMc.isSlotWidget(widget)) return;
			JsonObject entry = widget(widget);
			entry.remove("hovered");
			out.add(entry);
		});
		return out;
	}

	/** Names what is drawn at this point, the innermost first. Null if it is only background. */
	static JsonObject under(Screen screen, double x, double y) {
		JsonObject out = new JsonObject();
		for (ClientMc.SlotBox slot : ClientMc.slots(screen)) {
			if (slot.slot().isActive() && x >= slot.x() && x < slot.x() + slot.width() && y >= slot.y() && y < slot.y() + slot.height()) {
				out.addProperty("slot", slot.slot().index);
				return out;
			}
		}
		JsonObject[] found = {null};
		int[] id = {0};
		walk(screen.children(), 0, (widget, depth) -> {
			if (ClientMc.isSlotWidget(widget)) return;
			ScreenRectangle box = widget.getRectangle();
			if (x >= box.left() && x < box.right() && y >= box.top() && y < box.bottom()) {
				found[0] = new JsonObject();
				found[0].addProperty("widget", id[0]);
				widget(widget).entrySet().forEach(field -> {
					if (!field.getKey().equals("hovered") && !field.getKey().equals("bounds")) found[0].add(field.getKey(), field.getValue());
				});
			}
			id[0]++;
		});
		if (found[0] != null) return found[0];
		String part = Parts.at(screen, x, y);
		if (part == null) return null;
		out.addProperty("part", part);
		return out;
	}

	/** What was last drawn beside the pointer, or null. */
	static JsonArray tooltip() {
		if (drawn.isEmpty()) return null;
		JsonArray text = new JsonArray();
		drawn.get(drawn.size() - 1).forEach(text::add);
		return text;
	}

	private enum TreeView { SCREEN, TOOLTIP }

	static JsonElement tree(Call call) {
		call.args.only();
		if (call.args.choice("view", TreeView.class, TreeView.SCREEN) == TreeView.TOOLTIP) {
			Frames.next(call);
			return ClientBridge.TICK.run(call, () -> {
				JsonObject out = new JsonObject();
				JsonArray all = new JsonArray();
				for (List<String> lines : drawn) {
					JsonArray text = new JsonArray();
					lines.forEach(text::add);
					all.add(text);
				}
				out.addProperty("revision", revision);
				out.addProperty("frame", Frames.count());
				// Vanilla draws at most one, last. Mods may draw more.
				out.add("tooltip", all.isEmpty() ? JsonNull.INSTANCE : all.get(all.size() - 1));
				if (all.size() > 1) out.add("all", all);
				return out;
			});
		}
		return ClientBridge.TICK.run(call, Screens::tree);
	}

	private static JsonObject tree() {
		Minecraft minecraft = Minecraft.getInstance();
		Screen screen = ClientMc.screen();
		JsonObject out = new JsonObject();
		out.addProperty("revision", revision);
		out.add("screen", describe(screen));
		out.addProperty("gui_scale", minecraft.getWindow().getGuiScale());
		out.addProperty("width", minecraft.getWindow().getGuiScaledWidth());
		out.addProperty("height", minecraft.getWindow().getGuiScaledHeight());
		if (ClientMc.overlay() != null) out.addProperty("overlay", ClientMc.overlay().getClass().getName());
		if (screen == null) {
			// What mods draw on the HUD.
			Parts.add(out, null);
			return out;
		}
		out.addProperty("pauses_game", screen.isPauseScreen());
		double[] pointer = ClientMc.pointer();
		JsonArray at = new JsonArray();
		at.add(World.round(pointer[0]));
		at.add(World.round(pointer[1]));
		out.add("pointer", at);

		if (screen instanceof AbstractContainerScreen<?> container && minecraft.player != null) {
			AbstractContainerMenu menu = container.getMenu();
			var registries = minecraft.level.registryAccess();
			out.add("carried", Reads.item(registries, menu.getCarried()));
			Slot hovered = ClientMc.hoveredSlot(container);
			out.add("hovered_slot", hovered == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(hovered.index));
			JsonArray slots = new JsonArray();
			for (ClientMc.SlotBox slot : ClientMc.slots(screen)) {
				JsonObject entry = new JsonObject();
				entry.addProperty("id", slot.slot().index);
				entry.addProperty("section", ClientMc.section(slot.slot()));
				entry.add("bounds", bounds(new ScreenRectangle(slot.x(), slot.y(), slot.width(), slot.height())));
				if (!slot.slot().isActive()) entry.addProperty("active", false);
				if (slot.slot().hasItem()) entry.add("item", Reads.item(registries, slot.slot().getItem()));
				slots.add(entry);
			}
			out.add("slots", slots);
		}

		listed = new ArrayList<>();
		listedAt = revision;
		Set<Object> seen = new HashSet<>();
		JsonArray widgets = new JsonArray();
		walk(screen.children(), 0, (widget, depth) -> {
			seen.add(widget);
			if (ClientMc.isSlotWidget(widget)) return;
			JsonObject entry = new JsonObject();
			entry.addProperty("id", listed.size());
			listed.add(widget);
			if (depth > 0) entry.addProperty("depth", depth);
			widget(widget).entrySet().forEach(field -> entry.add(field.getKey(), field.getValue()));
			widgets.add(entry);
		});
		out.add("widgets", widgets);
		JsonArray labels = new JsonArray();
		for (Renderable renderable : ClientMc.renderables(screen)) {
			if (!seen.contains(renderable) && renderable instanceof AbstractWidget label) labels.add(widget(label));
		}
		if (!labels.isEmpty()) out.add("labels", labels);
		Parts.add(out, screen);
		return out;
	}
}
