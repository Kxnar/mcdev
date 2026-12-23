package heliograph.client;

import heliograph.Heliograph;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.core.WritableRegistry;

public final class HeliographClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		MenuScreens.register((WritableRegistry<MenuScreens.ScreenConstructor<?, ?>>) BuiltInClientRegistries.MENU_SCREEN, Heliograph.KILN_MENU, KilnScreen::new);
		var renderers = (WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER;
		BlockEntityRenderers.register(renderers, Heliograph.HELIOSTAT_ENTITY, context -> new EmitterRenderer<>());
		BlockEntityRenderers.register(renderers, Heliograph.CHAMBER_ENTITY, context -> new EmitterRenderer<>());
		HudElementRegistry.addLast(Heliograph.id("look"), new LookHud());
	}
}
