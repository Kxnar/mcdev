package fixture;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class Hud implements Function<Object, List<Map<String, Object>>> {
	@Override
	public List<Map<String, Object>> apply(Object screen) {
		return List.of(Map.of("id", "speed", "role", "meter", "value", Fixture.speed, "max", 9, "bounds", new int[] {4, 4, 20, 6}));
	}
}
