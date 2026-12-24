package dev.mcdev;

import java.io.IOException;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.tools.agent.MixinAgent;

/**
 * Applies mixins that did not exist when the game started. Mixin itself reads its list once and refuses
 * targets that are already loaded, because it cannot change those. With its agent and a Java that can, it
 * works, so this adds them to the list the way Mixin would have.
 */
final class NewMixins {
	/** Mixin's own description of a mixin, and the list it is on. */
	private record Known(Object config, Object info, List<String> targets) {
	}

	/** The annotations Mixin leaves on what it merged into a class. */
	private static final String MERGED = "org/spongepowered/asm/mixin/transformer/meta/";
	private static IMixinTransformer real;

	private final Instrumentation jvm;
	private final IMixinTransformer transformer;
	private final Object processor;
	private final List<Known> added = new ArrayList<>();
	private final List<String> removed = new ArrayList<>();

	NewMixins(Instrumentation jvm) {
		this.jvm = jvm;
		this.transformer = guard();
		this.processor = get(this.transformer, "processor");
	}

	/**
	 * Stands between the agent and Mixin, for what the virtual machine does when a class changes shape.
	 * It loads the subclasses again too, and shows them to the agent with their mixins already in them.
	 * Applying those once more would fail, or run a mod's code twice. And if an interface is taken away, it
	 * empties fields of that type all over the game, even when what they hold still has it.
	 *
	 * @return Mixin's own transformer
	 */
	static synchronized IMixinTransformer guard() {
		if (real != null) return real;
		Object agent = ((List<?>) get(null, MixinAgent.class, "agents")).get(0);
		IMixinTransformer transformer = (IMixinTransformer) get(agent, "classTransformer");
		set(agent, "classTransformer", Proxy.newProxyInstance(NewMixins.class.getClassLoader(), new Class<?>[] {IMixinTransformer.class}, (proxy, method, args) -> {
			boolean one = method.getName().equals("transformClassBytes") && args[2] instanceof byte[];
			if (one && new String((byte[]) args[2], StandardCharsets.ISO_8859_1).contains(MERGED)) return args[2];
			// The agent of older Mixins, such as 0.15.5, asks with slashes. Nothing goes by that name, so every mixin would be left out.
			if (one && args[1] instanceof String name) args[1] = name.replace('/', '.');
			try {
				Object result = method.invoke(transformer, args);
				return one ? keepInterfaces((byte[]) result) : result;
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}));
		return real = transformer;
	}

	/** Adds the interfaces that the running class has and its new code does not. */
	private static byte[] keepInterfaces(byte[] code) throws ClassNotFoundException {
		ClassReader reader = new ClassReader(code);
		Set<String> interfaces = new LinkedHashSet<>(List.of(reader.getInterfaces()));
		boolean missing = false;
		for (Class<?> type : Class.forName(reader.getClassName().replace('/', '.'), false, NewMixins.class.getClassLoader()).getInterfaces()) {
			missing |= interfaces.add(type.getName().replace('.', '/'));
		}
		if (!missing) return code;
		ClassWriter writer = new ClassWriter(reader, 0);
		reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
			@Override
			public void visit(int version, int access, String name, String signature, String superName, String[] before) {
				super.visit(version, access, name, null, superName, interfaces.toArray(String[]::new));
			}
		}, 0);
		return writer.toByteArray();
	}

	/** Why nothing would apply this mixin even after a restart, or null if something does. */
	String unlisted(String mixin) throws IOException {
		Object config = this.configOf(mixin);
		if (config == null) return mixin + " is in no package that a mixins.json of this mod names. A new mixins.json needs a restart";
		String file = (String) call(config, "getName"), name = this.relative(config, mixin);
		boolean client = FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
		for (String line : Files.readAllLines(Bridge.runDirectory().resolve("resources"))) {
			Path source = Path.of(line.split("\t")[0]).resolve(file);
			if (!Files.exists(source)) continue;
			String text = Files.readString(source);
			JsonObject json;
			try {
				json = JsonParser.parseString(text).getAsJsonObject();
			} catch (JsonParseException | IllegalStateException e) {
				// The build fills in the list.
				if (text.contains("${")) return null;
				throw new Failure("invalid_resource", source + " is not valid JSON, nothing was changed: " + e.getMessage());
			}
			for (String key : List.of("mixins", client ? "client" : "server")) {
				if (!json.has(key)) continue;
				for (JsonElement listed : json.getAsJsonArray(key)) if (listed.getAsString().equals(name)) return null;
			}
			return mixin + " is not listed in " + source + " for this side, so nothing applies it";
		}
		return mixin + " belongs to " + file + ", which is not among the project's resources";
	}

	/** Adds a mixin and applies it to its targets. */
	void add(String mixin, Map<String, byte[]> fresh) throws ReflectiveOperationException, IOException {
		Object config = this.configOf(mixin);
		IMixinService service = (IMixinService) get(config, "service");
		// Mixin asks whether a target is loaded, to refuse it.
		IClassTracker nothingLoaded = (IClassTracker) Proxy.newProxyInstance(IClassTracker.class.getClassLoader(), new Class<?>[] {IClassTracker.class},
				(proxy, method, args) -> method.getName().equals("isClassLoaded") ? Boolean.FALSE : invoke(method, service.getClassTracker(), args));
		Object asking = Proxy.newProxyInstance(IMixinService.class.getClassLoader(), new Class<?>[] {IMixinService.class},
				(proxy, method, args) -> method.getName().equals("getClassTracker") ? nothingLoaded : invoke(method, service, args));
		List<?> mixins = (List<?>) get(config, "mixins");
		int count = mixins.size();
		set(config, "service", asking);
		try {
			method(config.getClass(), "prepareMixins").invoke(config, "mcdev", List.of(this.relative(config, mixin)), false, get(this.processor, "extensions"));
		} catch (InvocationTargetException e) {
			this.forget(mixin);
			((List<?>) get(config, "pendingMixins")).clear();
			throw invalid(mixin, e.getCause());
		} finally {
			set(config, "service", service);
		}
		if (mixins.size() == count) {
			this.forget(mixin);
			throw invalid(mixin, new IllegalStateException("Mixin skipped it. The game's log may say why"));
		}
		Object info = mixins.get(count);
		set(info, "service", service);
		Known known = known(config, info);
		this.added.add(known);
		try {
			call(info, "validate");
			for (Object listener : (List<?>) get(config, "listeners")) {
				Method onInit = method(Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig$IListener"), "onInit");
				onInit.invoke(listener, info);
			}
		} catch (InvocationTargetException e) {
			throw invalid(mixin, e.getCause());
		}
		this.apply(mixin, known, fresh);
	}

	private void apply(String mixin, Known known, Map<String, byte[]> fresh) throws IOException {
		Map<String, Class<?>> loaded = new HashMap<>();
		for (Class<?> type : this.jvm.getAllLoadedClasses()) {
			if (type.getClassLoader() == NewMixins.class.getClassLoader()) loaded.put(type.getName(), type);
		}
		for (String target : known.targets) {
			String name = target.replace('/', '.');
			Class<?> type = loaded.get(name);
			// One that is not loaded yet gets the mixin when it is.
			if (type == null) continue;
			byte[] original = fresh.containsKey(name) ? fresh.get(name) : FabricLauncherBase.getLauncher().getClassByteArray(name, true);
			try {
				// Once without consequences, because the agent only logs what goes wrong.
				this.transformer.transformClassBytes(name, name, original.clone());
				this.jvm.redefineClasses(new ClassDefinition(type, original));
			} catch (Throwable e) {
				// Mixin throws errors of its own that are no LinkageError.
				throw invalid(mixin, e);
			}
		}
	}

	/** Whether Mixin applies it at the moment. */
	boolean applies(String mixin) {
		return this.find(mixin) != null;
	}

	private Known find(String mixin) {
		Object config = this.configOf(mixin);
		if (config == null) return null;
		for (Object info : (List<?>) get(config, "mixins")) {
			if (call(info, "getClassName").equals(mixin)) return known(config, info);
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static Known known(Object config, Object info) {
		return new Known(config, info, List.copyOf((List<String>) call(info, "getTargetClasses")));
	}

	/** Takes a mixin out of its targets. */
	void remove(String mixin, Map<String, byte[]> fresh) throws ReflectiveOperationException, IOException {
		Known known = this.find(mixin);
		if (known == null) return;
		this.removed.add(mixin);
		this.forget(known);
		this.apply(mixin, known, fresh);
	}

	private void forget(Known known) throws ReflectiveOperationException {
		String name = (String) call(known.info, "getClassName");
		method(known.config.getClass(), "removeMixin").invoke(known.config, known.info);
		((List<?>) get(known.config, "mixins")).remove(known.info);
		this.forget(name);
	}

	/** Puts everything back. Returns what could not be. */
	List<String> undo(Map<String, byte[]> before) {
		List<String> stuck = new ArrayList<>();
		for (Known known : List.copyOf(this.added)) {
			try {
				String name = (String) call(known.info, "getClassName");
				this.forget(known);
				this.apply(name, known, before);
			} catch (Throwable e) {
				Bridge.LOGGER.warn("cannot take back a mixin", e);
				stuck.addAll(known.targets);
			}
		}
		for (String mixin : this.removed) {
			try {
				this.add(mixin, before);
			} catch (Throwable e) {
				Bridge.LOGGER.warn("cannot put back a mixin", e);
				stuck.add(mixin);
			}
		}
		return stuck;
	}

	/** Mixin never reads the same mixin twice. */
	private void forget(String mixin) {
		((Set<?>) get(null, this.configType(), "globalMixinList")).remove(mixin);
	}

	private Class<?> configType() {
		try {
			return Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig");
		} catch (ClassNotFoundException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Failure invalid(String mixin, Throwable cause) {
		JsonObject detail = new JsonObject();
		StringBuilder why = new StringBuilder();
		for (Throwable next = cause; next != null && why.length() < 2000; next = next.getCause()) {
			if (next.getMessage() != null && why.indexOf(next.getMessage()) < 0) why.append(why.length() == 0 ? "" : ": ").append(next.getMessage());
		}
		detail.addProperty("mixin", mixin);
		return new Failure("invalid_mixin", "Mixin cannot apply " + mixin + ", nothing was changed: " + (why.length() == 0 ? cause : why), detail);
	}

	/** The configuration whose package a mixin is in. */
	private Object configOf(String mixin) {
		Object found = null;
		int longest = 0;
		for (Object config : (List<?>) get(this.processor, "configs")) {
			String in = (String) call(config, "getMixinPackage");
			if (in == null || in.length() <= longest || !mixin.startsWith(in)) continue;
			found = config;
			longest = in.length();
		}
		return found;
	}

	private String relative(Object config, String mixin) {
		return mixin.substring(((String) call(config, "getMixinPackage")).length());
	}

	// Mixin keeps all of this to itself.

	private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (InvocationTargetException e) {
			throw e.getCause();
		}
	}

	private static Field field(Class<?> type, String name) throws NoSuchFieldException {
		Field field = type.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}

	private static Object get(Object of, String name) {
		return get(of, of.getClass(), name);
	}

	private static Object get(Object of, Class<?> type, String name) {
		try {
			return field(type, name).get(of);
		} catch (ReflectiveOperationException e) {
			throw unknown(e);
		}
	}

	private static void set(Object of, String name, Object value) {
		try {
			field(of.getClass(), name).set(of, value);
		} catch (ReflectiveOperationException e) {
			throw unknown(e);
		}
	}

	private static Method method(Class<?> type, String name) {
		for (Method method : type.getDeclaredMethods()) {
			if (!method.getName().equals(name)) continue;
			method.setAccessible(true);
			return method;
		}
		throw unknown(new NoSuchMethodException(type.getName() + "." + name));
	}

	private static Object call(Object of, String name) {
		try {
			return method(of.getClass(), name).invoke(of);
		} catch (InvocationTargetException e) {
			if (e.getCause() instanceof RuntimeException cause) throw cause;
			throw unknown(e);
		} catch (ReflectiveOperationException e) {
			throw unknown(e);
		}
	}

	private static Failure unknown(ReflectiveOperationException e) {
		return new Failure("unsupported", "this version of Mixin works differently inside, so new mixins need a restart: " + e);
	}
}
