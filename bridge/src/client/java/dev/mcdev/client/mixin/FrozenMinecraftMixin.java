//? if <1.20.5 {
/*package dev.mcdev.client.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.mcdev.Ticks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Minecraft.class)
abstract class FrozenMinecraftMixin {
	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;tick()V"))
	private boolean mcdev$particles(ParticleEngine particles) {
		return Ticks.ACTIVE.runsNormally();
	}

	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;tick()V"))
	private boolean mcdev$clouds(LevelRenderer renderer) {
		return Ticks.ACTIVE.runsNormally();
	}
}
*///?}
