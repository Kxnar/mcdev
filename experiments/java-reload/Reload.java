import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

import com.sun.tools.attach.VirtualMachine;

/**
 * Compiles one source file away from the project's build output and swaps its already loaded class
 * in the running game, between two server ticks. Anything it cannot vouch for needs a restart.
 */
public final class Reload {
	/** Reload PID SOURCE CLASS SCRATCH_DIRECTORY */
	public static void main(String[] args) throws Exception {
		Path source = Path.of(args[1]).toRealPath();
		Path output = Files.createTempDirectory(Path.of(args[3]), "java-reload");
		Path result = output.resolve("result");
		VirtualMachine game = VirtualMachine.attach(args[0]);
		String error;
		try {
			String classpath = game.getSystemProperties().getProperty("java.class.path");
			int failed = ToolProvider.getSystemJavaCompiler().run(null, System.err, System.err,
					"-d", output.resolve("classes").toString(), "-cp", classpath, "-proc:none", "-implicit:none", "-g", "--release", "25", source.toString());
			if (failed != 0) throw new IllegalStateException("the source does not compile, nothing was changed");
			Path self = Path.of(Reload.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			game.loadAgent(self.toString(), args[2] + "\t" + output);
			error = Files.exists(result) ? Files.readString(result) : "the game did not answer, so the outcome is unknown";
		} finally {
			game.detach();
			try (Stream<Path> files = Files.walk(output)) {
				for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
			}
		}
		if (!error.isEmpty()) {
			System.err.println("restart required: " + error);
			System.exit(1);
		}
		System.out.println("reloaded " + args[2] + " in process " + args[0]);
	}

	/** Runs inside the game, on the attach thread. */
	public static void agentmain(String argument, Instrumentation jvm) throws Exception {
		String[] args = argument.split("\t");
		Path output = Path.of(args[1]);
		String error;
		try {
			swap(jvm, args[0], output.resolve("classes"));
			error = "";
		} catch (Throwable t) {
			error = t.toString();
		}
		Files.writeString(output.resolve("result"), error);
	}

	private static void swap(Instrumentation jvm, String name, Path classes) throws Exception {
		Class<?> target = loaded(jvm, name);
		byte[] fresh = onlyClass(classes, name);
		requireUntransformed(target, name);

		Object server = loaded(jvm, "dev.mcdev.World").getMethod("server").invoke(null);
		CompletableFuture<Void> done = new CompletableFuture<>();
		// Work handed to the server runs between ticks, never inside one.
		((java.util.concurrent.Executor) server).execute(() -> {
			try {
				// The JVM itself refuses added, removed or changed fields, methods and supertypes.
				jvm.redefineClasses(new ClassDefinition(target, fresh));
				done.complete(null);
			} catch (Throwable t) {
				done.completeExceptionally(t);
			}
		});
		try {
			done.get(10, TimeUnit.SECONDS);
		} catch (java.util.concurrent.ExecutionException e) {
			throw e.getCause() instanceof Exception cause ? cause : e;
		}
	}

	private static Class<?> loaded(Instrumentation jvm, String name) {
		List<Class<?>> found = Arrays.<Class<?>>stream(jvm.getAllLoadedClasses()).filter(c -> c.getName().equals(name)).toList();
		if (found.size() != 1) throw new IllegalStateException(name + (found.isEmpty() ? " is not loaded yet" : " is loaded more than once"));
		return found.getFirst();
	}

	private static byte[] onlyClass(Path classes, String name) throws IOException {
		Path wanted = classes.resolve(name.replace('.', '/') + ".class");
		try (Stream<Path> files = Files.walk(classes)) {
			List<Path> built = files.filter(Files::isRegularFile).toList();
			if (!built.equals(List.of(wanted))) throw new IllegalStateException("the source must hold exactly the class " + name + ", but it compiled to " + built.size());
		}
		return Files.readAllBytes(wanted);
	}

	/** New bytes would drop whatever Fabric or a mixin wove into the running class. */
	private static void requireUntransformed(Class<?> target, String name) throws Exception {
		Object launcher = Class.forName("net.fabricmc.loader.impl.launch.FabricLauncherBase").getMethod("getLauncher").invoke(null);
		Method bytes = Class.forName("net.fabricmc.loader.impl.launch.FabricLauncher").getMethod("getClassByteArray", String.class, boolean.class);
		byte[] raw = (byte[]) bytes.invoke(launcher, name, false), prepared = (byte[]) bytes.invoke(launcher, name, true);
		if (raw == null || !Arrays.equals(raw, prepared)) throw new IllegalStateException("Fabric transforms " + name);
		for (Method method : target.getDeclaredMethods()) {
			for (Annotation annotation : method.getDeclaredAnnotations()) {
				if (annotation.annotationType().getSimpleName().equals("MixinMerged")) throw new IllegalStateException("a mixin changes " + name);
			}
		}
	}
}
