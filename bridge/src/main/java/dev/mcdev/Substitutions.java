package dev.mcdev;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Bytes that replace single files inside the project's own resource packs, at the pack's normal
 * priority, until the game restarts. The project's source tree itself is never mounted.
 */
public final class Substitutions {
	private static final long SIZE_LIMIT = 64L << 20;

	private record Key(PackType type, String pack, Identifier id) {
	}

	/** One of the project's resource source directories and the build output it is copied to. */
	private record Root(Path source, Path output, String mod) {
	}

	/** An edited file that may be applied. */
	public record Edit(PackType type, String pack, Identifier id, Path file, byte[] bytes) {
		private Key key() {
			return new Key(this.type, this.pack, this.id);
		}
	}

	private static final Map<Key, byte[]> ACTIVE = new ConcurrentHashMap<>();
	private static CompletableFuture<List<Root>> roots = CompletableFuture.completedFuture(List.of());
	/** Files the build copied unchanged into the launched mod. Only these can be replaced from source. */
	private static final Set<String> PLAIN = ConcurrentHashMap.newKeySet();
	private static volatile String failed;

	private Substitutions() {
	}

	/** Compares sources with build output before anything is edited. */
	static void init() {
		String list = System.getProperty("mcdev.resources");
		if (list == null) return;
		roots = CompletableFuture.supplyAsync(() -> {
			List<Root> found = new ArrayList<>();
			try {
				for (String line : Files.readAllLines(Path.of(list))) {
					String[] pair = line.split("\t");
					if (pair.length != 2 || !Files.isDirectory(Path.of(pair[0])) || !Files.isDirectory(Path.of(pair[1]))) continue;
					Path source = Path.of(pair[0]).toRealPath(), output = Path.of(pair[1]).toRealPath();
					found.add(new Root(source, output, modOf(output)));
					try (Stream<Path> files = Files.walk(source)) {
						for (Path file : (Iterable<Path>) files.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS))::iterator) {
							String relative = source.relativize(file).toString().replace(java.io.File.separatorChar, '/');
							Path built = output.resolve(relative);
							if (Files.isRegularFile(built) && Files.mismatch(file, built) == -1) PLAIN.add(relative);
						}
					}
				}
			} catch (IOException e) {
				Bridge.LOGGER.warn("Live reload is unavailable: could not read the project's resources", e);
			}
			return found;
		});
	}

	private static String modOf(Path output) throws IOException {
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			for (Path root : mod.getRootPaths()) {
				if (Files.exists(root) && root.getFileSystem() == output.getFileSystem() && root.toRealPath().equals(output)) return mod.getMetadata().getId();
			}
		}
		return null;
	}

	/** Called for every lookup in a pack. */
	public static IoSupplier<InputStream> apply(PackResources pack, PackType type, Identifier id, IoSupplier<InputStream> original) {
		if (ACTIVE.isEmpty() || original == null) return original;
		byte[] bytes = ACTIVE.get(new Key(type, pack.packId(), id));
		return bytes == null ? original : () -> new ByteArrayInputStream(bytes);
	}

	public static boolean isActive(PackType type, String pack, Identifier id) {
		return ACTIVE.containsKey(new Key(type, pack, id));
	}

	private static Failure restart(String reason) {
		return new Failure("restart_required", reason);
	}

	private record Source(Path file, String mod, byte[] bytes) {
	}

	/** Reads the project's current copy of a resource and refuses anything it cannot place exactly. */
	private static Source readSource(PackType type, Identifier id) {
		if (failed != null) throw restart("an earlier reload failed (" + failed + "), so restart before more edits");
		for (String part : id.getPath().split("/", -1)) {
			if (part.isEmpty() || part.equals(".") || part.equals("..")) throw Failure.badRequest("not a resource file: " + id);
		}
		String relative = type.getDirectory() + "/" + id.getNamespace() + "/" + id.getPath();
		List<Root> holders = new ArrayList<>();
		for (Root root : roots.join()) {
			if (Files.exists(root.source.resolve(relative), LinkOption.NOFOLLOW_LINKS)) holders.add(root);
		}
		if (holders.isEmpty()) {
			if (PLAIN.contains(relative)) throw restart(relative + " was deleted");
			throw new Failure("not_found", "no " + relative + " in the project's resource directories");
		}
		if (holders.size() > 1) throw restart(relative + " exists in several source directories");
		Root root = holders.get(0);
		Path file = root.source.resolve(relative);
		try {
			if (!file.toRealPath().equals(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw restart(relative + " is reached through a link");
			if (!PLAIN.contains(relative)) throw restart(relative + " is new or is changed by the build");
			if (root.mod == null) throw restart("no loaded mod uses " + root.output);
			if (Files.size(file) > SIZE_LIMIT) throw Failure.badRequest(relative + " is too large");
			return new Source(file, root.mod, Files.readAllBytes(file));
		} catch (IOException e) {
			throw new Failure("not_found", "could not read " + file + ": " + e.getMessage());
		}
	}

	/** Checks that the project's pack supplies this file now and that nothing overrides it. */
	public static Edit prepare(PackType type, Identifier id, ResourceManager manager, boolean merged) {
		Source source = readSource(type, id);
		List<Resource> stack = manager.getResourceStack(id);
		if (stack.stream().noneMatch(resource -> resource.sourcePackId().equals(source.mod))) throw restart("the " + source.mod + " pack does not supply " + id);
		if (!merged && !stack.get(stack.size() - 1).sourcePackId().equals(source.mod)) throw restart(stack.get(stack.size() - 1).sourcePackId() + " overrides " + id);
		return new Edit(type, source.mod, id, source.file, source.bytes);
	}

	/** Puts the edit in place. Returns the bytes it replaced, for {@link #undo}. */
	public static byte[] put(Edit edit) {
		return ACTIVE.put(edit.key(), edit.bytes);
	}

	/** Backs out an edit that failed to apply. The game may be in a mixed state, so further edits need a restart. */
	public static Failure undo(Edit edit, byte[] previous, String reason) {
		if (previous == null) ACTIVE.remove(edit.key());
		else ACTIVE.put(edit.key(), previous);
		failed = reason;
		return restart(reason);
	}

	/** The reload finished: does the game now read exactly the requested bytes? */
	public static boolean effective(Edit edit, ResourceManager manager, boolean merged) {
		// The stack names the mod even where the winner alone would name a group of mods.
		List<Resource> stack = manager.getResourceStack(edit.id);
		for (Resource resource : merged || stack.isEmpty() ? stack : stack.subList(stack.size() - 1, stack.size())) {
			if (!resource.sourcePackId().equals(edit.pack)) continue;
			try (InputStream in = resource.open()) {
				return Arrays.equals(in.readAllBytes(), edit.bytes);
			} catch (IOException e) {
				return false;
			}
		}
		return false;
	}
}
