//? if <1.20.5 {
/*package dev.mcdev.mixin;

import dev.mcdev.Ticks;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Level.class)
abstract class FrozenLevelMixin {
	@Inject(method = "tickBlockEntities", at = @At("HEAD"), cancellable = true)
	private void mcdev$blockEntities(CallbackInfo info) {
		if (!Ticks.ACTIVE.runsNormally()) info.cancel();
	}
}
*///?}
