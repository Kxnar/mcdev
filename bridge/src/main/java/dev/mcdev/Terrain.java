package dev.mcdev;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import net.fabricmc.loader.api.FabricLoader;

/** What the test world is made of. dev.gradle writes it beside the world, so it stays true for as long as the world exists. */
public record Terrain(boolean normal, long seed) {
	public static Terrain ofRun() {
		Path file = FabricLoader.getInstance().getGameDir().resolve("terrain");
		try {
			String[] words = Files.exists(file) ? Files.readString(file).strip().split(" ") : new String[] {"flat", "0"};
			return new Terrain(words[0].equals("normal"), Long.parseLong(words[1]));
		} catch (IOException | RuntimeException e) {
			throw new IllegalStateException(file + " is damaged", e);
		}
	}

	@Override
	public String toString() {
		return this.normal ? "normal, seed " + this.seed : "flat";
	}
}
