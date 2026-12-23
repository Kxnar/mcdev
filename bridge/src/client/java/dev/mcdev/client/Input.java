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
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.sdl.SDLKeyboard;

/**
 * A keyboard and mouse that exist only inside the game. Events enter where Minecraft receives them
 * from the window, so screens and key bindings behave as they do for a person. Client thread only.
 */
public final class Input {
	private static final int SHIFT = 3, CONTROL = 192, ALT = 768;

	private static final Set<InputConstants.Key> DOWN = new LinkedHashSet<>();
	/** The in-game clipboard. The desktop's is never read or written. */
	private static String clipboard = "";

	/** One use or attack that may only land on what the request aimed at. */
	static final class Shot {
		private final Predicate<HitResult> expected;
		HitResult hit;
		boolean refused;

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
			if (key.getType() == InputConstants.Type.KEYBOARD && key.getValue() == scancode) return true;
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
		if (current.hit == null) {
			current.hit = hit;
			current.refused = !current.expected.test(hit);
		}
		return !current.refused;
	}

	static void expect(Shot next) {
		shot = next;
	}

	// Events.

	static InputConstants.Key named(String name) {
		KeyMapping mapping = KeyMapping.get(name);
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

	private static int modifiers() {
		int mask = 0;
		if (isDown(InputConstants.getKey("key.keyboard.left.shift").getValue()) || isDown(InputConstants.getKey("key.keyboard.right.shift").getValue())) mask |= SHIFT;
		if (isDown(InputConstants.getKey("key.keyboard.left.control").getValue()) || isDown(InputConstants.getKey("key.keyboard.right.control").getValue())) mask |= CONTROL;
		if (isDown(InputConstants.getKey("key.keyboard.left.alt").getValue()) || isDown(InputConstants.getKey("key.keyboard.right.alt").getValue())) mask |= ALT;
		return mask;
	}

	static void set(InputConstants.Key key, boolean down) {
		if (down ? !DOWN.add(key) : !DOWN.remove(key)) return;
		Minecraft minecraft = Minecraft.getInstance();
		long window = minecraft.getWindow().handle();
		if (key.getType() == InputConstants.Type.MOUSE) {
			minecraft.mouseHandler.onButton(window, new MouseButtonInfo(key.getValue(), modifiers()), down ? 1 : 0);
		} else {
			int keycode = SDLKeyboard.SDL_GetKeyFromScancode(key.getValue(), (short) 0, false);
			minecraft.keyboardHandler.keyPress(window, down ? 1 : 0, new KeyEvent(key.getValue(), keycode, modifiers(), false));
		}
	}

	static InputConstants.Key button(int button) {
		return InputConstants.Type.MOUSE.getOrCreate(button);
	}

	/** Releases whatever a request or an earlier world left pressed. */
	static void releaseAll() {
		shot = null;
		List<InputConstants.Key> keys = new ArrayList<>(DOWN);
		for (InputConstants.Key key : keys.reversed()) set(key, false);
	}

	static void type(String text) {
		Minecraft minecraft = Minecraft.getInstance();
		InputConstants.Key enter = InputConstants.getKey("key.keyboard.enter");
		text.replace("\r\n", "\n").codePoints().forEach(point -> {
			if (point == '\n') {
				set(enter, true);
				set(enter, false);
			} else {
				minecraft.keyboardHandler.textInput(minecraft.getWindow().handle(), Character.toString(point));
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
		minecraft.mouseHandler.onMove(window.handle(), toX, toY, 0, 0);
	}

	static double[] pointer() {
		Minecraft minecraft = Minecraft.getInstance();
		return new double[] {minecraft.mouseHandler.getScaledXPos(minecraft.getWindow()), minecraft.mouseHandler.getScaledYPos(minecraft.getWindow())};
	}

	static void scroll(double amount) {
		Minecraft minecraft = Minecraft.getInstance();
		minecraft.mouseHandler.onScroll(minecraft.getWindow().handle(), 0, amount);
	}

	/** Two requests in quick succession are not a double click unless asked for. */
	static void forgetLastClick() {
		Minecraft.getInstance().mouseHandler.lastClick = null;
	}
}
