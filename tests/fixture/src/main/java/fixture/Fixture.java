package fixture;

import java.util.function.Supplier;

import net.fabricmc.api.ModInitializer;

public final class Fixture implements ModInitializer {
	static int speed = 3;
	/** Counted up by the mixin, once per server tick. */
	public static long counted;

	/** Held since the start, the way event listeners are. */
	static final Supplier<String> HELD = () -> "held";

	@Override
	public void onInitialize() {
		System.out.println("fixture says " + greeting());
	}

	/** The smoke test edits this line and reloads the class. */
	static String greeting() {
		return "hello";
	}
}
