package dev.mcdev;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.Set;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns the run: checks that this is a development launch, takes the run lock and opens the socket. */
public final class Bridge implements ModInitializer, DedicatedServerModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("mcdev");
	/** Set by dev.gradle. Without it, or outside a development environment, the mod does nothing. */
	private static final String RUN = System.getProperty("mcdev.run");
	public static final boolean ACTIVE = RUN != null && FabricLoader.getInstance().isDevelopmentEnvironment();
	public static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
	public static final Events EVENTS = new Events();

	// Held until the process exits.
	private static FileChannel lockFile;
	private static Link link;

	public static Path runDirectory() {
		return Path.of(RUN);
	}

	@Override
	public void onInitialize() {
		if (!ACTIVE) {
			LOGGER.warn("mcdev is inactive: it only runs when dev.gradle launches a development game");
			return;
		}
		boolean client = FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
		Path run = runDirectory();
		try {
			checkPrivate(run);
			Path game = run.resolve(client ? "client" : "server").toRealPath();
			if (!FabricLoader.getInstance().getGameDir().toRealPath().equals(game)) {
				throw new IOException("the game directory is not " + game);
			}
			lockFile = FileChannel.open(run.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			FileLock lock = lockFile.tryLock();
			if (lock == null) throw new IOException("another game already owns this run");
			Substitutions.init();
			Randomness.init();
			JavaReload.remember();
		} catch (IOException e) {
			throw new IllegalStateException("mcdev cannot own " + run + ": " + e.getMessage(), e);
		}
	}

	@Override
	public void onInitializeServer() {
		if (ACTIVE) listen();
	}

	/** Opens the socket. A client does this once its half can answer, so no request meets a client that looks like a server. */
	public static void listen() {
		Path run = runDirectory();
		try {
			link = new Link(run.resolve("sock"), Router::handle);
		} catch (IOException e) {
			throw new IllegalStateException("mcdev cannot listen in " + run + ": " + e.getMessage(), e);
		}
		LOGGER.info("mcdev is listening in {}", run);
	}

	private static UserPrincipal user(Path run) throws IOException {
		UserPrincipalLookupService accounts = run.getFileSystem().getUserPrincipalLookupService();
		String name = System.getProperty("user.name");
		if (WINDOWS) {
			try {
				// The name alone can also be that of the computer.
				return accounts.lookupPrincipalByName(System.getenv("USERDOMAIN") + "\\" + name);
			} catch (UserPrincipalNotFoundException local) {
				// Not every session says where the account is from.
			}
		}
		return accounts.lookupPrincipalByName(name);
	}

	private static void checkPrivate(Path run) throws IOException {
		if (!Files.isDirectory(run, LinkOption.NOFOLLOW_LINKS)) throw new IOException("not a directory");
		UserPrincipal me = user(run);
		if (!Files.getOwner(run).equals(me)) throw new IOException("owned by someone else");
		// Windows has these instead of permissions.
		AclFileAttributeView rules = Files.getFileAttributeView(run, AclFileAttributeView.class);
		if (WINDOWS && rules != null) {
			if (rules.getAcl().stream().anyMatch(rule -> rule.type() == AclEntryType.ALLOW && !rule.principal().equals(me))) throw new IOException("other users can access it");
			return;
		}
		Set<PosixFilePermission> open = Files.getPosixFilePermissions(run);
		open.removeAll(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
		if (!open.isEmpty()) throw new IOException("other users can access it");
	}
}
