package dev.mcdev.client;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import dev.mcdev.Failure;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;

/**
 * A keyboard and mouse that exist only inside the game. Events enter where Minecraft receives them
 * from the window, so screens and key bindings behave as they do for a person. Client thread only.
 */
public final class Input {
	private static final Set<InputConstants.Key> DOWN = new LinkedHashSet<>();
	/** The in-game clipboard. The desktop's is never read or written. */
	private static String clipboard = "";

	/** One use or attack that may only land on what the request aimed at. */
	static final class Shot {
		private final Predicate<HitResult> expected;
		HitResult hit;
		/** How often the game acted on the press, and whether its own code ran or a mod's took over. */
		int fired;
		boolean refused, reachedGame;

		Shot(Predicate<HitResult> expected) {
			this.expected = expected;
		}
	}

	private static Shot shot;

	private Input() {
	}

	// Hooks.

	public static boolean isDown(int scancode) {
		for (InputConstants.Key key : DOWN) {
			if (ClientMc.isKeyboard(key) && key.getValue() == scancode) return true;
		}
		return false;
	}

	public static String clipboard() {
		return clipboard;
	}

	public static void clipboard(String text) {
		clipboard = text;
	}

	/** Called as Minecraft is about to use or attack whatever is under the crosshair. */
	public static boolean mayFire(HitResult hit) {
		Shot current = shot;
		if (current == null) return true;
		if (current.fired++ == 0) {
			current.hit = hit;
			current.refused = !current.expected.test(hit);
		}
		return !current.refused;
	}

	/** Called once the game's own handling starts, which a mod may prevent. */
	public static void reachedGame() {
		if (shot != null) shot.reachedGame = true;
	}

	static void expect(Shot next) {
		shot = next;
	}

	// Events.

	static InputConstants.Key named(String name) {
		KeyMapping mapping = ClientMc.mapping(name);
		if (mapping != null) return bound(mapping);
		String key = switch (name) {
			case "shift" -> "left.shift";
			case "control", "ctrl" -> "left.control";
			case "alt" -> "left.alt";
			default -> name;
		};
		for (String full : List.of("key.keyboard." + key, "key." + key, key)) {
			try {
				InputConstants.Key found = InputConstants.getKey(full);
				if (!found.equals(InputConstants.UNKNOWN)) return found;
			} catch (IllegalArgumentException e) {
				// Not this spelling.
			}
		}
		throw Failure.badRequest("unknown key " + name);
	}

	static InputConstants.Key bound(KeyMapping mapping) {
		if (mapping.isUnbound()) throw new Failure("unbound", mapping.getName() + " has no key");
		return mapping.key;
	}

	private static boolean either(String key) {
		return isDown(InputConstants.getKey("key.keyboard.left." + key).getValue()) || isDown(InputConstants.getKey("key.keyboard.right." + key).getValue());
	}

	private static int modifiers() {
		return ClientMc.modifiers(either("shift"), either("control"), either("alt"));
	}

	static void set(InputConstants.Key key, boolean down) {
		if (down ? !DOWN.add(key) : !DOWN.remove(key)) return;
		if (key.getType() == InputConstants.Type.MOUSE) ClientMc.mouseButton(key.getValue(), modifiers(), down);
		else ClientMc.key(key.getValue(), modifiers(), down);
	}

	static InputConstants.Key button(int button) {
		return InputConstants.Type.MOUSE.getOrCreate(button);
	}

	static <T> List<T> reversed(List<T> list) {
		List<T> out = new ArrayList<>(list);
		java.util.Collections.reverse(out);
		return out;
	}

	/** Releases whatever a request or an earlier world left pressed. */
	static void releaseAll() {
		shot = null;
		List<InputConstants.Key> keys = new ArrayList<>(DOWN);
		for (InputConstants.Key key : reversed(keys)) set(key, false);
	}

	static void type(String text) {
		InputConstants.Key enter = InputConstants.getKey("key.keyboard.enter");
		text.replace("\r\n", "\n").codePoints().forEach(point -> {
			if (point == '\n') {
				set(enter, true);
				set(enter, false);
			} else {
				ClientMc.text(point);
			}
		});
	}

	/** Moves the pointer to GUI-scaled coordinates. */
	static void point(double x, double y) {
		Minecraft minecraft = Minecraft.getInstance();
		Window window = minecraft.getWindow();
		double toX = x * window.getScreenWidth() / window.getGuiScaledWidth(), toY = y * window.getScreenHeight() / window.getGuiScaledHeight();
		// Vanilla swallows the first movement after a screen opens to hide the jump from recentring the cursor.
		minecraft.mouseHandler.ignoreFirstMove = false;
		ClientMc.movePointer(toX, toY);
	}

	static void scroll(double amount) {
		Minecraft minecraft = Minecraft.getInstance();
		minecraft.mouseHandler.onScroll(ClientMc.window(), 0, amount);
	}

	/** Two requests in quick succession are not a double click unless asked for. */
	static void forgetLastClick() {
		ClientMc.forgetLastClick();
	}
}
