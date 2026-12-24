//? if <1.20.5 {
/*package dev.mcdev.client.mixin;

import dev.mcdev.Ticks;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class FrozenClientLevelMixin {
	@Inject(method = {"tickTime", "animateTick"}, at = @At("HEAD"), cancellable = true)
	private void mcdev$world(CallbackInfo info) {
		if (!Ticks.ACTIVE.runsNormally()) info.cancel();
	}

	@Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
	private void mcdev$entity(Entity entity, CallbackInfo info) {
		if (!Ticks.ACTIVE.mayTick(entity)) info.cancel();
	}
}
*///?}
