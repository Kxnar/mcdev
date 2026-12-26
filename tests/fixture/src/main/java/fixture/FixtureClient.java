package fixture;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

public final class FixtureClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		// A command that only the client knows.
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("fixtureclient").executes(context -> {
			Clicks.used = 100;
			return 1;
		})));
	}
}
