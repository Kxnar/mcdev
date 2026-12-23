package heliograph.client;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** For mcdev's tree command: names what this mod draws itself. Uses JDK types only, and nothing calls it in a normal game. */
public final class DevTree implements Function<Object, List<Map<String, Object>>> {
	@Override
	public List<Map<String, Object>> apply(Object screen) {
		List<Part> parts = screen instanceof KilnScreen kiln ? kiln.parts() : screen == null ? LookHud.parts() : List.of();
		return parts.stream().map(Part::describe).toList();
	}
}
