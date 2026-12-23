package heliograph;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** For mcdev's tweak command. Uses JDK types only, and nothing calls it in a normal game. */
public final class DevTweaks implements Supplier<List<Map<String, Object>>> {
	@Override
	public List<Map<String, Object>> get() {
		return List.of(
				Map.of("id", "heliograph:heliostat.output", "min", 1, "max", 200,
						"get", (Supplier<Object>) () -> HeliostatBlockEntity.output,
						"set", (Consumer<Object>) value -> HeliostatBlockEntity.output = (int) value),
				Map.of("id", "heliograph:beam.width", "min", 0.25, "max", 4, "thread", "client",
						"get", (Supplier<Object>) () -> EmitterBlockEntity.beamWidth,
						"set", (Consumer<Object>) value -> EmitterBlockEntity.beamWidth = (float) value));
	}
}
