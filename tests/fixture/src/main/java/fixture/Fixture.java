package fixture;

import java.util.function.Supplier;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Items;

public final class Fixture implements ModInitializer {
	static int speed = 3;
	/** Counted up by the mixin, once per server tick. */
	public static long counted;

	/** Held since the start, the way event listeners are. */
	static final Supplier<String> HELD = () -> "held";

	@Override
	public void onInitialize() {
		System.out.println("fixture says " + greeting());
		// An ID without naming its class, which has another name in older versions.
		var pack = BuiltInRegistries.ITEM.getKey(Items.STICK).withPath("extra");
		ResourceManagerHelper.registerBuiltinResourcePack(pack, FabricLoader.getInstance().getModContainer("fixture").orElseThrow(), ResourcePackActivationType.ALWAYS_ENABLED);
		// What a mod's mistake in its commands does to the world. tests/lifecycle/real.py asks for it.
		if (System.getenv("FIXTURE_BREAK") != null) {
			CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
				throw new IllegalStateException("fixture breaks on purpose");
			});
		}
	}

	/** The smoke test edits this line and reloads the class. */
	static String greeting() {
		return "hello";
	}
}
