package fixture;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class Exposed implements Supplier<List<Map<String, Object>>> {
	@Override
	public List<Map<String, Object>> get() {
		return List.of(
				Map.of("id", "speed", "get", (Supplier<Object>) () -> Fixture.speed, "set", (Consumer<Object>) value -> Fixture.speed = (Integer) value, "min", 1, "max", 9),
				Map.of("id", "greeting", "get", (Supplier<Object>) Fixture::greeting, "set", (Consumer<Object>) value -> { }),
				Map.of("id", "counted", "get", (Supplier<Object>) () -> Fixture.counted, "set", (Consumer<Object>) value -> Fixture.counted = (Long) value),
				Map.of("id", "take", "get", (Supplier<Object>) () -> Clicks.take, "set", (Consumer<Object>) value -> Clicks.take = (String) value),
				Map.of("id", "used", "get", (Supplier<Object>) () -> Clicks.used, "set", (Consumer<Object>) value -> Clicks.used = (Integer) value),
				Map.of("id", "attacked", "get", (Supplier<Object>) () -> Clicks.attacked, "set", (Consumer<Object>) value -> Clicks.attacked = (Integer) value));
	}
}
