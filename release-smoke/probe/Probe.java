package dev.mcdev.release;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Function;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;

/**
 * Waits until the client has loaded, opens a new world, plays a few seconds of it and quits. Each step is written
 * to a file, because the game can exit with 0 without having started.
 *
 * It is compiled against Fabric Loader alone and finds Minecraft by name, so one source serves every version:
 * intermediary names before 26.1, the game's own from then on.
 */
public final class Probe implements ClientModInitializer {
	private static final String WORLD = "mcdev-release";
	private static final int SETTLED_POLLS = 10;
	private static final int WORLD_TICKS = 100;

	private final Path report = Path.of(System.getProperty("mcdev.release.report"));
	private final String nonce = System.getProperty("mcdev.release.nonce");
	private final String target = System.getProperty("mcdev.release.target");
	private final boolean obfuscated = exists("net.minecraft.class_310");

	private String phase = "starting";
	private String detail = "";
	private int polls;
	private boolean opening;

	@Override
	public void onInitializeClient() {
		write();
		if (FabricLoader.getInstance().getModContainer(this.target).isEmpty()) {
			this.phase = "missing_mod";
			write();
			// Nothing the game does from here on could make this pass.
			Runtime.getRuntime().halt(1);
		}
		Thread thread = new Thread(this::watch, "mcdev release probe");
		thread.setDaemon(true);
		thread.start();
	}

	private void watch() {
		try {
			while (!this.phase.equals("ready")) {
				Thread.sleep(200);
				Object minecraft = call(type("net.minecraft.client.Minecraft", "class_310"), null, "getInstance", "method_1551");
				if (minecraft == null) continue;
				boolean[] done = new boolean[1];
				Throwable[] failed = new Throwable[1];
				((Executor) minecraft).execute(() -> {
					try {
						poll(minecraft);
					} catch (Throwable t) {
						failed[0] = t;
					} finally {
						synchronized (done) {
							done[0] = true;
							done.notifyAll();
						}
					}
				});
				synchronized (done) {
					while (!done[0]) done.wait();
				}
				if (failed[0] != null) throw failed[0];
			}
		} catch (Throwable t) {
			StringWriter trace = new StringWriter();
			t.printStackTrace(new PrintWriter(trace));
			this.phase = "probe_failed";
			this.detail = trace.toString();
			write();
			Runtime.getRuntime().halt(1);
		}
	}

	/** On the client thread. */
	private void poll(Object minecraft) throws Exception {
		Object overlay, screen;
		if (this.obfuscated) {
			overlay = call(minecraft.getClass(), minecraft, null, "method_18506");
			screen = field(minecraft, null, "field_1755");
		} else {
			// Both moved to the GUI in 26.2.
			Object gui = field(minecraft, "gui", null);
			overlay = call(gui.getClass(), gui, "overlay", null);
			screen = call(gui.getClass(), gui, "screen", null);
		}
		Object level = field(minecraft, "level", "field_1687");
		Object player = field(minecraft, "player", "field_1724");
		int ticks = player == null ? 0 : (int) field(player, "tickCount", "field_6012");
		String before = this.phase;
		String shown = screen == null ? "none" : screen.getClass().getName();

		if (!this.opening) {
			this.phase = "loading";
			// A mod may show its own title screen, so any screen will do once resources are in.
			this.polls = overlay == null && screen != null ? this.polls + 1 : 0;
			if (this.polls >= SETTLED_POLLS) {
				this.opening = true;
				this.phase = "opening_world";
				this.detail = "from screen " + shown;
				write();
				openWorld(minecraft, screen);
				return;
			}
		} else if (level != null && player != null) {
			this.phase = ticks >= WORLD_TICKS ? "ready" : "in_world";
		}
		String now = "screen " + shown + (overlay == null ? "" : ", overlay " + overlay.getClass().getName())
				+ (player == null ? "" : ", player tick " + ticks / 20 * 20);
		if (!now.equals(this.detail) || !before.equals(this.phase)) {
			this.detail = now;
			write();
		}
		if (this.phase.equals("ready")) call(minecraft.getClass(), minecraft, "stop", "method_1592");
	}

	/** An ordinary survival world, with the fixed seed and settings of Minecraft's demo. */
	private void openWorld(Object minecraft, Object screen) throws Exception {
		Object settings = constant(type("net.minecraft.server.MinecraftServer", null), "DEMO_SETTINGS", "field_17704");
		Object options = constant(type("net.minecraft.world.level.levelgen.WorldOptions", "class_5285"), "DEMO_OPTIONS", "field_40367");
		Method dimensions = method(type("net.minecraft.world.level.levelgen.presets.WorldPresets", "class_5317"),
				"createNormalWorldDimensions", "method_41598");
		Function<Object, Object> normal = registries -> {
			try {
				return dimensions.invoke(null, registries);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		};
		Object flows = call(minecraft.getClass(), minecraft, "createWorldOpenFlows", "method_41735");
		Method create = method(flows.getClass(), "createFreshLevel", "method_41895");
		// The screen to return to on failure was added in 1.20.5.
		if (create.getParameterCount() == 4) create.invoke(flows, WORLD, settings, options, normal);
		else create.invoke(flows, WORLD, settings, options, normal, screen);
	}

	// Names.

	private static boolean exists(String name) {
		try {
			Class.forName(name, false, Probe.class.getClassLoader());
			return true;
		} catch (ClassNotFoundException e) {
			return false;
		}
	}

	private Class<?> type(String name, String intermediary) throws ClassNotFoundException {
		return Class.forName(this.obfuscated && intermediary != null ? "net.minecraft." + intermediary : name);
	}

	private Method method(Class<?> owner, String name, String intermediary) throws NoSuchMethodException {
		String wanted = this.obfuscated ? intermediary : name;
		for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
			for (Method method : c.getDeclaredMethods()) {
				if (method.getName().equals(wanted) && !method.isBridge()) {
					method.setAccessible(true);
					return method;
				}
			}
		}
		throw new NoSuchMethodException(owner.getName() + "." + wanted);
	}

	private Object call(Class<?> owner, Object self, String name, String intermediary) throws ReflectiveOperationException {
		return method(owner, name, intermediary).invoke(self);
	}

	private Object field(Object self, String name, String intermediary) throws ReflectiveOperationException {
		return get(self.getClass(), self, name, intermediary);
	}

	private Object constant(Class<?> owner, String name, String intermediary) throws ReflectiveOperationException {
		return get(owner, null, name, intermediary);
	}

	private Object get(Class<?> owner, Object self, String name, String intermediary) throws ReflectiveOperationException {
		String wanted = this.obfuscated ? intermediary : name;
		for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
			for (Field field : c.getDeclaredFields()) {
				if (field.getName().equals(wanted)) {
					field.setAccessible(true);
					return field.get(self);
				}
			}
		}
		throw new NoSuchFieldException(owner.getName() + "." + wanted);
	}

	// The report.

	private void write() {
		List<String> mods = new ArrayList<>();
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			List<String> paths = new ArrayList<>();
			// Mods nested in another JAR have no path of their own.
			if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH) {
				for (Path path : mod.getOrigin().getPaths()) paths.add(quote(path.toAbsolutePath().toString()));
			}
			mods.add("{\"id\":" + quote(mod.getMetadata().getId()) + ",\"version\":" + quote(mod.getMetadata().getVersion().getFriendlyString())
					+ ",\"paths\":[" + String.join(",", paths) + "]}");
		}
		String json = "{\"nonce\":" + quote(this.nonce) + ",\"phase\":" + quote(this.phase) + ",\"detail\":" + quote(this.detail)
				+ ",\"mods\":[" + String.join(",", mods) + "]}";
		try {
			Path next = this.report.resolveSibling(this.report.getFileName() + ".new");
			Files.writeString(next, json);
			for (int tries = 1;; tries++) {
				try {
					Files.move(next, this.report, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
					return;
				} catch (java.nio.file.AccessDeniedException e) {
					// Windows refuses while the script reads the last one.
					if (tries == 50) throw e;
					java.util.concurrent.locks.LockSupport.parkNanos(20_000_000);
				}
			}
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private static String quote(String text) {
		StringBuilder out = new StringBuilder("\"");
		for (char c : text.toCharArray()) {
			if (c == '"' || c == '\\') out.append('\\').append(c);
			else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
			else out.append(c);
		}
		return out.append('"').toString();
	}
}
