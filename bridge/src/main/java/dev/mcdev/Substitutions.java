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
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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

	/** Where Fabric looks for the packs a mod registers besides its own. */
	private static final Pattern BUNDLED = Pattern.compile("resourcepacks/(.+?)/(?:assets|data)/.+");
	private static final int FILES = 500;

	/** One of the project's resource source directories, the build output it is copied to and the packs bundled in it. */
	private record Root(Path source, Path output, String mod, Set<String> bundled) {
	}

	/** Where a resource is in the project. The bundled pack is null for the mod's own resources. */
	private record Place(Root root, String bundled, String relative) {
		private boolean exists() {
			return Files.exists(this.root.source.resolve(this.relative), LinkOption.NOFOLLOW_LINKS);
		}
	}

	/** An edited file that may be applied. */
	public record Edit(PackType type, String pack, Identifier id, Path file, byte[] bytes) {
		private Key key() {
			return new Key(this.type, this.pack, this.id);
		}
	}

	/** An edit in place, and the bytes it replaced. */
	public record Applied(Edit edit, byte[] previous) {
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
					Set<String> bundled = new TreeSet<>();
					found.add(new Root(source, output, modOf(output), bundled));
					try (Stream<Path> files = Files.walk(source)) {
						for (Path file : (Iterable<Path>) files.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS))::iterator) {
							String relative = source.relativize(file).toString();
							Matcher pack = BUNDLED.matcher(relative);
							if (pack.matches()) bundled.add(pack.group(1));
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

	private record Source(Path file, String mod, String bundled, byte[] bytes) {
	}

	/** Without a name, the mod's own file comes before one in a bundled pack. */
	private static List<Place> find(String relative, String wanted) {
		List<Place> own = new ArrayList<>(), bundled = new ArrayList<>();
		boolean known = wanted == null;
		for (Root root : roots.join()) {
			if (wanted == null) own.add(new Place(root, null, relative));
			for (String name : root.bundled) {
				if (wanted != null && !wanted.equals(name)) continue;
				known = true;
				bundled.add(new Place(root, name, "resourcepacks/" + name + "/" + relative));
			}
		}
		if (!known) throw new Failure("not_found", "the game started without a resourcepacks/" + wanted + " in the project's resource directories");
		own.removeIf(place -> !place.exists());
		bundled.removeIf(place -> !place.exists());
		if (!own.isEmpty()) return own;
		Set<String> names = bundled.stream().map(Place::bundled).collect(Collectors.toCollection(TreeSet::new));
		if (names.size() > 1) throw Failure.badRequest("several bundled packs have " + relative + ", name one with pack: " + String.join(", ", names));
		return bundled;
	}

	/** Reads the project's current copy of a resource and refuses anything it cannot place exactly. */
	private static Source readSource(PackType type, Identifier id, String wanted) {
		if (failed != null) throw restart("an earlier reload failed (" + failed + "), so restart before more edits");
		for (String part : id.getPath().split("/", -1)) {
			if (part.isEmpty() || part.equals(".") || part.equals("..")) throw Failure.badRequest("not a resource file: " + id);
		}
		String path = type.getDirectory() + "/" + id.getNamespace() + "/" + id.getPath();
		List<Place> places = find(path, wanted);
		if (places.isEmpty()) {
			String deleted = wanted == null ? path : "resourcepacks/" + wanted + "/" + path;
			if (PLAIN.contains(deleted)) throw restart(deleted + " was deleted");
			throw new Failure("not_found", "no " + deleted + " in the project's resource directories");
		}
		String relative = places.get(0).relative;
		if (places.size() > 1) throw restart(relative + " exists in several source directories");
		Root root = places.get(0).root;
		Path file = root.source.resolve(relative);
		try {
			if (!file.toRealPath().equals(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw restart(relative + " is reached through a link");
			if (!PLAIN.contains(relative)) throw restart(relative + " is new or is changed by the build");
			if (root.mod == null) throw restart("no loaded mod uses " + root.output);
			if (Files.size(file) > SIZE_LIMIT) throw Failure.badRequest(relative + " is too large");
			return new Source(file, root.mod, places.get(0).bundled, Files.readAllBytes(file));
		} catch (IOException e) {
			throw new Failure("not_found", "could not read " + file + ": " + e.getMessage());
		}
	}

	/** The ID of the pack this file is in, if the game uses that pack. A mod may register a bundled one under any namespace. */
	private static String packOf(Source source, Identifier id, List<Resource> stack) {
		List<String> suppliers = stack.stream().map(Resource::sourcePackId).toList();
		if (source.bundled == null) {
			if (suppliers.contains(source.mod)) return source.mod;
			throw restart("the " + source.mod + " pack does not supply " + id);
		}
		String usual = source.mod + ":" + source.bundled;
		if (suppliers.contains(usual)) return usual;
		return suppliers.stream().filter(pack -> pack.endsWith(":" + source.bundled)).findFirst()
				.orElseThrow(() -> new Failure("not_loaded", "the game does not use " + id + " from resourcepacks/" + source.bundled + ". Is that pack registered and turned on?"));
	}

	/** Checks that the project's packs supply these files now and that nothing overrides them. Changes nothing. */
	public static List<Edit> prepare(PackType type, Args args, ResourceManager manager, Predicate<Identifier> merged) {
		String wanted = args.string("pack", null);
		List<Edit> out = new ArrayList<>();
		for (Identifier id : args.idOrIds(FILES)) {
			Source source = readSource(type, id, wanted);
			List<Resource> stack = manager.getResourceStack(id);
			String pack = packOf(source, id, stack);
			String winner = stack.get(stack.size() - 1).sourcePackId();
			if (!merged.test(id) && !winner.equals(pack)) throw restart(winner + " overrides " + id + " from " + pack);
			out.add(new Edit(type, pack, id, source.file, source.bytes));
		}
		return out;
	}

	/** Puts the edits in place. */
	public static List<Applied> put(List<Edit> edits) {
		return edits.stream().map(edit -> new Applied(edit, ACTIVE.put(edit.key(), edit.bytes))).toList();
	}

	/** Backs out edits that failed to apply. The game may be in a mixed state, so further edits need a restart. */
	public static Failure undo(List<Applied> applied, String reason) {
		for (Applied one : applied) {
			if (one.previous == null) ACTIVE.remove(one.edit.key());
			else ACTIVE.put(one.edit.key(), one.previous);
		}
		failed = reason;
		return restart(reason);
	}

	/** One file is described by the reply itself, several by a list in it. */
	public static JsonObject result(List<Applied> applied, Function<Edit, JsonObject> describe) {
		List<JsonObject> files = applied.stream().map(one -> {
			JsonObject file = new JsonObject();
			file.addProperty("id", one.edit.id.toString());
			file.addProperty("pack", one.edit.pack);
			file.addProperty("source", one.edit.file.toString());
			describe.apply(one.edit).entrySet().forEach(entry -> file.add(entry.getKey(), entry.getValue()));
			return file;
		}).toList();
		if (files.size() == 1) return files.get(0);
		JsonObject out = new JsonObject();
		JsonArray list = new JsonArray();
		files.forEach(list::add);
		out.add("files", list);
		return out;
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
