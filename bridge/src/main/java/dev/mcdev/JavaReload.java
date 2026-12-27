package dev.mcdev;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Compiles edited Java sources and replaces the classes of the running game, all or none. Sponge's mixin
 * agent, which dev.gradle adds, applies changed mixins to their targets again. An ordinary Java only takes
 * other method bodies. JetBrains' also takes new methods, fields, supertypes and mixins.
 */
final class JavaReload {
	/** A Gradle source set that is part of this game. dev.gradle lists them. */
	private record SourceSet(List<Path> sources, List<Path> outputs, List<String> classpath, List<String> options) {
	}

	/** A class that was compiled again. The file is where the build keeps it. Before is null for one the game did not start with. */
	private record Fresh(String name, Path file, byte[] before, byte[] after) {
	}

	/** What replaces the code of a loaded class. Mixins can be loaded twice, once for Mixin and once for the game. */
	private record Swap(Fresh fresh, List<Class<?>> types, byte[] running, boolean initialise) {
		ClassDefinition[] to(byte[] code) {
			return this.types.stream().map(type -> new ClassDefinition(type, code)).toArray(ClassDefinition[]::new);
		}
	}

	private static final long STARTED = ManagementFactory.getRuntimeMXBean().getStartTime();
	/** Whether this Java can add to a class, or take from it, while it runs. */
	private static final boolean FLEXIBLE = flexible();
	/** The project's classes as the game has them, by file. Guarded by the router's mutation slot. */
	private static final Map<Path, byte[]> CURRENT = new HashMap<>();
	/** New mixins that no mixins.json lists yet. Guarded in the same way. */
	private static final Set<String> UNLISTED = new TreeSet<>();

	private JavaReload() {
	}

	private static boolean flexible() {
		try {
			var options = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
			return Boolean.parseBoolean(options.getVMOption("AllowEnhancedClassRedefinition").getValue());
		} catch (IllegalArgumentException | LinkageError e) {
			return false;
		}
	}

	/** Keeps what the game starts with. Another build may overwrite the files before the first reload. */
	static void remember() {
		try {
			for (SourceSet set : sourceSets()) {
				for (Path output : set.outputs) {
					for (Path file : files(output)) if (file.toString().endsWith(".class")) CURRENT.put(file, Files.readAllBytes(file));
				}
			}
		} catch (IOException | Failure | JsonParseException e) {
			Bridge.LOGGER.debug("cannot read the project's classes", e);
		}
	}

	static boolean flexibleHere() {
		return FLEXIBLE;
	}

	static JsonObject reload(Call call) {
		long begun = System.nanoTime();
		Instrumentation jvm = instrumentation();
		NewMixins.guard();
		try {
			List<SourceSet> sets = sourceSets();
			Map<Path, SourceSet> stale = new LinkedHashMap<>();
			for (SourceSet set : sets) findStale(set, stale);
			Map<String, Fresh> fresh = new TreeMap<>();
			// Classes another build made since the game started or the last reload.
			for (SourceSet set : sets) findBuilt(set, fresh);
			if (!stale.isEmpty()) compile(sets, stale, fresh);
			JsonObject out = apply(call, jvm, fresh, orphans(sets));
			JsonArray sources = new JsonArray();
			stale.keySet().forEach(path -> sources.add(path.toString()));
			out.add("compiled", sources);
			out.addProperty("elapsed_ms", (System.nanoTime() - begun) / 1_000_000);
			return out;
		} catch (IOException e) {
			throw new Failure("unavailable", "the project's classes cannot be read: " + e);
		}
	}

	private static Instrumentation instrumentation() {
		try {
			Field field = Class.forName("org.spongepowered.tools.agent.MixinAgent").getDeclaredField("instrumentation");
			field.setAccessible(true);
			Instrumentation jvm = (Instrumentation) field.get(null);
			if (jvm != null) return jvm;
		} catch (ReflectiveOperationException | RuntimeException e) {
			Bridge.LOGGER.debug("no mixin agent", e);
		}
		throw new Failure("unavailable", "the game runs without the mixin agent, so its classes cannot be replaced");
	}

	private static List<SourceSet> sourceSets() throws IOException {
		Path list = Bridge.runDirectory().resolve("java.json");
		if (!Files.exists(list)) throw new Failure("unavailable", list + " is missing, start the game with the current dev.gradle");
		Set<Path> loaded = Stream.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)).map(Path::of).collect(Collectors.toSet());
		List<SourceSet> sets = new ArrayList<>();
		for (JsonElement element : JsonParser.parseString(Files.readString(list)).getAsJsonArray()) {
			JsonObject json = element.getAsJsonObject();
			List<Path> outputs = strings(json, "outputs").stream().map(Path::of).toList();
			// Tests and the like are not in the game.
			if (outputs.stream().noneMatch(loaded::contains)) continue;
			sets.add(new SourceSet(strings(json, "sources").stream().map(Path::of).toList(), outputs, strings(json, "classpath"), strings(json, "options")));
		}
		if (sets.isEmpty()) throw new Failure("unavailable", "none of the project's source sets is on the game's classpath");
		return sets;
	}

	private static List<String> strings(JsonObject json, String key) {
		List<String> out = new ArrayList<>();
		json.getAsJsonArray(key).forEach(value -> out.add(value.getAsString()));
		return out;
	}

	private static List<Path> files(Path root) throws IOException {
		if (!Files.isDirectory(root)) return List.of();
		try (Stream<Path> files = Files.walk(root)) {
			return files.filter(Files::isRegularFile).sorted().toList();
		}
	}

	/** Like make: a source newer than its class needs compiling. */
	private static void findStale(SourceSet set, Map<Path, SourceSet> stale) throws IOException {
		FileTime newestClass = FileTime.fromMillis(0);
		for (Path output : set.outputs) {
			for (Path file : files(output)) {
				FileTime time = Files.getLastModifiedTime(file);
				if (time.compareTo(newestClass) > 0) newestClass = time;
			}
		}
		for (Path root : set.sources) {
			for (Path file : files(root)) {
				String name = root.relativize(file).toString();
				FileTime time = Files.getLastModifiedTime(file);
				if (name.endsWith(".kt") && time.compareTo(newestClass) > 0) {
					throw new Failure("unsupported", file + " is Kotlin. Run ./gradlew classes and then reload again, which loads what Gradle built");
				}
				if (!name.endsWith(".java") || name.endsWith("-info.java")) continue;
				Path built = set.outputs.get(0).resolve(name.substring(0, name.length() - ".java".length()) + ".class");
				if (!Files.exists(built) || time.compareTo(Files.getLastModifiedTime(built)) > 0) stale.put(file, set);
			}
		}
	}

	private static String className(Path output, Path file) {
		String path = output.relativize(file).toString();
		return path.substring(0, path.length() - ".class".length()).replace(java.io.File.separatorChar, '.');
	}

	private static void findBuilt(SourceSet set, Map<String, Fresh> fresh) throws IOException {
		for (Path output : set.outputs) {
			for (Path file : files(output)) {
				if (!file.toString().endsWith(".class") || Files.getLastModifiedTime(file).toMillis() <= STARTED) continue;
				byte[] built = Files.readAllBytes(file), current = CURRENT.get(file);
				if (Arrays.equals(built, current)) continue;
				String name = className(output, file);
				fresh.put(name, new Fresh(name, file, current, built));
			}
		}
	}

	/** Mixins whose source is gone, by class file. */
	private static Map<Path, String> orphans(List<SourceSet> sets) {
		Map<Path, String> out = new HashMap<>();
		for (SourceSet set : sets) {
			for (Map.Entry<Path, byte[]> entry : CURRENT.entrySet()) {
				Path output = set.outputs.get(0);
				if (!entry.getKey().startsWith(output)) continue;
				String name = className(output, entry.getKey());
				String source = name.split("\\$")[0].replace('.', '/') + ".java";
				if (set.sources.stream().anyMatch(root -> Files.exists(root.resolve(source))) || !Shape.isMixin(Shape.read(entry.getValue()))) continue;
				out.put(entry.getKey(), name);
			}
		}
		return out;
	}

	private static final class Output extends SimpleJavaFileObject {
		final String name;
		final FileObject source;
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

		Output(String name, FileObject source) {
			super(URI.create("memory:///" + name.replace('.', '/') + ".class"), Kind.CLASS);
			this.name = name;
			this.source = source;
		}

		@Override
		public OutputStream openOutputStream() {
			return this.bytes;
		}
	}

	private static void compile(List<SourceSet> sets, Map<Path, SourceSet> stale, Map<String, Fresh> fresh) throws IOException {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null) throw new Failure("unavailable", "the game runs on a Java without a compiler. Run ./gradlew classes and then reload again");
		Set<String> classpath = new LinkedHashSet<>();
		for (SourceSet set : sets) set.outputs.forEach(path -> classpath.add(path.toString()));
		for (SourceSet set : sets) classpath.addAll(set.classpath);
		List<String> options = new ArrayList<>(stale.values().iterator().next().options);
		options.addAll(List.of("-classpath", String.join(java.io.File.pathSeparator, classpath), "-proc:none", "-implicit:none", "-g", "-nowarn"));

		List<Output> outputs = new ArrayList<>();
		DiagnosticCollector<JavaFileObject> problems = new DiagnosticCollector<>();
		try (var standard = compiler.getStandardFileManager(problems, Locale.ROOT, StandardCharsets.UTF_8)) {
			JavaFileManager memory = new ForwardingJavaFileManager<JavaFileManager>(standard) {
				@Override
				public JavaFileObject getJavaFileForOutput(Location location, String name, JavaFileObject.Kind kind, FileObject sibling) {
					Output output = new Output(name, sibling);
					outputs.add(output);
					return output;
				}
			};
			boolean ok;
			try {
				ok = compiler.getTask(null, memory, problems, options, null, standard.getJavaFileObjectsFromPaths(stale.keySet())).call();
			} catch (IllegalArgumentException | IllegalStateException e) {
				throw new Failure("compile_failed", "the compiler refused the project's options: " + e.getMessage() + ". Run ./gradlew classes and then reload again");
			}
			if (!ok) throw compileFailure(problems.getDiagnostics());
		}
		for (Output output : outputs) {
			SourceSet set = stale.get(Path.of(output.source.toUri()));
			Path file = set.outputs.get(0).resolve(output.name.replace('.', '/') + ".class");
			fresh.put(output.name, new Fresh(output.name, file, CURRENT.get(file), output.bytes.toByteArray()));
		}
	}

	private static Failure compileFailure(Collection<Diagnostic<? extends JavaFileObject>> problems) {
		JsonArray errors = new JsonArray();
		for (Diagnostic<? extends JavaFileObject> problem : problems) {
			if (problem.getKind() != Diagnostic.Kind.ERROR || errors.size() >= 20) continue;
			JsonObject error = new JsonObject();
			if (problem.getSource() != null) error.addProperty("file", Path.of(problem.getSource().toUri()).toString());
			error.addProperty("line", problem.getLineNumber());
			error.addProperty("message", problem.getMessage(Locale.ROOT));
			errors.add(error);
		}
		JsonObject detail = new JsonObject();
		detail.add("errors", errors);
		return new Failure("compile_failed", "the sources do not compile, nothing was changed. If they need annotation processors, run ./gradlew classes and then reload again", detail);
	}

	private static JsonObject apply(Call call, Instrumentation jvm, Map<String, Fresh> fresh, Map<Path, String> orphans) throws IOException {
		Map<String, List<Class<?>>> live = new HashMap<>();
		for (Class<?> type : jvm.getAllLoadedClasses()) {
			if (!fresh.containsKey(type.getName())) continue;
			List<Class<?>> types = live.computeIfAbsent(type.getName(), name -> new ArrayList<>());
			// Changing Mixin's own copy is what makes it apply a mixin again, so that goes first.
			types.add(type.getClassLoader() == JavaReload.class.getClassLoader() ? types.size() : 0, type);
		}
		List<String> shape = new ArrayList<>(), stays = new ArrayList<>(), impossible = new ArrayList<>(), added = new ArrayList<>();
		JsonObject methods = new JsonObject();
		List<Swap> plain = new ArrayList<>(), mixins = new ArrayList<>();
		List<Fresh> all = new ArrayList<>(), unloaded = new ArrayList<>();
		for (Fresh next : fresh.values()) {
			boolean mixin = Shape.isMixin(Shape.read(next.after));
			// Its class can also be left over from an earlier game.
			if (mixin && (next.before == null || !new NewMixins(jvm).applies(next.name))) UNLISTED.add(next.name);
			List<Class<?>> types = live.get(next.name);
			if (types == null) {
				all.add(next);
				unloaded.add(next);
				continue;
			}
			if (next.before == null) {
				all.add(next);
				(mixin ? mixins : plain).add(new Swap(next, types, next.after, false));
				continue;
			}
			Shape.Change change = Shape.between(next.before, next.after, FLEXIBLE);
			Fresh fitted = new Fresh(next.name, next.file, next.before, change.bytes());
			all.add(fitted);
			// The same code compiled again.
			if (change.nothing()) continue;
			shape.addAll(change.shape());
			stays.addAll(change.stays());
			// A new field already says so.
			if (change.stays().stream().noneMatch(note -> note.endsWith("objects that already existed")) && change.methods().stream().anyMatch(name -> name.startsWith("<init>"))) stays.add("objects of " + next.name + " that already exist were made by the old constructor");
			impossible.addAll(change.impossible());
			if (!change.methods().isEmpty()) {
				JsonArray names = new JsonArray();
				change.methods().forEach(names::add);
				methods.add(next.name, names);
			}
			(mixin ? mixins : plain).add(new Swap(fitted, types, change.running(), change.initialising() != null));
		}
		if (!impossible.isEmpty()) throw restart(impossible, null);
		// One that was refused and then deleted is in neither.
		UNLISTED.removeIf(name -> !fresh.containsKey(name) && CURRENT.keySet().stream().noneMatch(file -> file.endsWith(name.replace('.', '/') + ".class")));
		NewMixins intake = UNLISTED.isEmpty() && orphans.isEmpty() ? null : new NewMixins(jvm);
		List<String> removed = orphans.values().stream().filter(name -> intake.applies(name)).toList();
		for (String name : UNLISTED) {
			String why = intake.unlisted(name);
			if (why == null) added.add(name);
			else stays.add(why);
		}
		if (!FLEXIBLE && !(added.isEmpty() && removed.isEmpty())) {
			throw restart(Stream.concat(added.stream().map(name -> "new mixin " + name), removed.stream().map(name -> "mixin " + name + " is gone")).toList(), null);
		}

		List<Path> created = new ArrayList<>();
		boolean done = false;
		try {
			// New classes first, because the changed ones may use them at once.
			for (Fresh next : all) {
				if (Files.exists(next.file)) continue;
				created.add(next.file);
				Files.createDirectories(next.file.getParent());
				Files.write(next.file, next.after);
			}
			swap(call, jvm, plain, mixins, intake, added, removed, shape, stays);
			done = true;
			List<String> replaced = Stream.of(plain.stream().map(next -> next.fresh.name), mixins.stream().map(next -> next.fresh.name), added.stream(), removed.stream()).flatMap(names -> names).distinct().toList();
			// The command line looks for these words when it explains a crash.
			if (!replaced.isEmpty()) Bridge.LOGGER.info("Java reload replaced {}", String.join(", ", replaced));
		} finally {
			if (!done) for (Path file : created) Files.deleteIfExists(file);
		}
		added.forEach(UNLISTED::remove);
		for (Path file : orphans.keySet()) {
			UNLISTED.remove(orphans.get(file));
			Files.deleteIfExists(file);
			CURRENT.remove(file);
		}
		for (Fresh next : all) {
			if (!Arrays.equals(next.after, Files.readAllBytes(next.file))) Files.write(next.file, next.after);
			// Newer than its source, even if nothing in it changed.
			else Files.setLastModifiedTime(next.file, FileTime.fromMillis(System.currentTimeMillis()));
			CURRENT.put(next.file, next.after);
		}

		JsonObject out = new JsonObject();
		out.add("replaced", array(Stream.concat(plain.stream(), mixins.stream()).map(next -> next.fresh.name).toList()));
		if (methods.size() > 0) out.add("changed", methods);
		if (!shape.isEmpty()) out.add("reshaped", array(shape));
		if (!added.isEmpty()) out.add("new_mixins", array(added));
		if (!removed.isEmpty()) out.add("removed_mixins", array(removed));
		List<String> notLoaded = unloaded.stream().map(Fresh::name).filter(name -> !added.contains(name) && !UNLISTED.contains(name)).toList();
		if (!notLoaded.isEmpty()) out.add("not_loaded_yet", array(notLoaded));
		if (!stays.isEmpty()) out.add("not_applied", array(stays));
		return out;
	}

	private static JsonArray array(List<String> values) {
		JsonArray out = new JsonArray();
		values.forEach(out::add);
		return out;
	}

	/** Runs between two server ticks, so no tick sees half of a change. */
	private static void swap(Call call, Instrumentation jvm, List<Swap> plain, List<Swap> mixins, NewMixins intake, List<String> added, List<String> removed, List<String> shape, List<String> stays) {
		if (plain.isEmpty() && mixins.isEmpty() && added.isEmpty() && removed.isEmpty()) return;
		Failure failure;
		if (World.loaded()) failure = World.THREAD.run(call, () -> trySwap(jvm, plain, mixins, intake, added, removed, shape, stays));
		else failure = trySwap(jvm, plain, mixins, intake, added, removed, shape, stays);
		if (failure != null) throw failure;
	}

	private static Failure trySwap(Instrumentation jvm, List<Swap> plain, List<Swap> mixins, NewMixins intake, List<String> added, List<String> removed, List<String> shape, List<String> stays) {
		List<Swap> applied = new ArrayList<>();
		Map<String, byte[]> after = new HashMap<>(), before = new HashMap<>();
		for (Swap next : plain) {
			after.put(next.fresh.name, next.fresh.after);
			if (next.fresh.before != null) before.put(next.fresh.name, next.fresh.before);
		}
		try {
			if (!plain.isEmpty()) {
				// The virtual machine checks every class before it replaces any.
				jvm.redefineClasses(plain.stream().flatMap(next -> Stream.of(next.to(next.running))).toArray(ClassDefinition[]::new));
				applied.addAll(plain);
			}
			for (Swap next : plain) if (next.initialise) initialise(next, stays);
			for (Swap next : mixins) {
				// Counted before it succeeds: a mixin with several targets may reach only some of them.
				applied.add(next);
				for (ClassDefinition definition : next.to(next.running)) jvm.redefineClasses(definition);
			}
			for (String mixin : removed) intake.remove(mixin, after);
			for (String mixin : added) intake.add(mixin, after);
			return null;
		} catch (Throwable e) {
			List<String> stuck = new ArrayList<>();
			for (Swap next : applied) {
				// Its code does not matter while nothing uses it: a mixin that was taken away and is refused now.
				if (next.fresh.before == null && added.contains(next.fresh.name)) continue;
				try {
					if (next.fresh.before == null) throw new UnsupportedOperationException("the earlier class is not known");
					for (ClassDefinition definition : next.to(next.fresh.before)) jvm.redefineClasses(definition);
				} catch (Throwable again) {
					stuck.add(next.fresh.name);
				}
			}
			if (intake != null) stuck.addAll(intake.undo(before));
			Failure failure = e instanceof Failure known ? known : restart(shape, e);
			if (stuck.isEmpty()) return failure;
			JsonObject detail = failure.detail == null ? new JsonObject() : failure.detail;
			detail.add("in_doubt", array(stuck));
			return new Failure("restart_required", failure.getMessage().replace("nothing was changed", "and some classes could not be put back"), detail);
		}
	}

	/** Static initialisers run once, so new static fields get their values this way. */
	private static void initialise(Swap next, List<String> stays) {
		for (Class<?> type : next.types) {
			try {
				var method = type.getDeclaredMethod(Shape.INITIALISER);
				method.setAccessible(true);
				method.invoke(null);
			} catch (ReflectiveOperationException | LinkageError e) {
				Throwable cause = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
				stays.add("the new static fields of " + next.fresh.name + " have no value: " + cause);
			}
		}
	}

	private static Failure restart(List<String> changes, Throwable cause) {
		JsonObject detail = new JsonObject();
		detail.add("changes", array(changes));
		if (cause != null) detail.addProperty("cause", cause.toString());
		return new Failure("restart_required", FLEXIBLE
				? "this change does not fit into a running game, nothing was changed. Stop the game and start it again"
				: "this Java can only replace the bodies of existing methods in a running game, nothing was changed. Stop the game and start it again. JetBrains' Java can do more: \"$MCDEV_HOME/get-jbr.sh\" " + (Runtime.version().feature() <= 21 ? 21 : 25) + " fetches it, and the next start uses it", detail);
	}
}
