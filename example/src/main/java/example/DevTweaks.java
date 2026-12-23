package example;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Optional: values mcdev may change while the game runs. Uses JDK types only, and nothing calls it otherwise. */
public final class DevTweaks implements Supplier<List<Map<String, Object>>> {
	@Override
	public List<Map<String, Object>> get() {
		return List.of(Map.of(
				"id", "example:crusher.speed",
				"min", 1, "max", 1200,
				"get", (Supplier<Object>) () -> CrusherBlockEntity.speed,
				"set", (Consumer<Object>) value -> CrusherBlockEntity.speed = (int) value));
	}
}
