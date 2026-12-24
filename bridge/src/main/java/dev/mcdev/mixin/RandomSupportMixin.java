package dev.mcdev.mixin;

import dev.mcdev.Randomness;
import net.minecraft.world.level.levelgen.RandomSupport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Where every generator without a seed of its own gets one. */
@Mixin(RandomSupport.class)
abstract class RandomSupportMixin {
	@Inject(method = "generateUniqueSeed", at = @At("HEAD"), cancellable = true)
	private static void mcdev$seeded(CallbackInfoReturnable<Long> info) {
		if (Randomness.seeded()) info.setReturnValue(Randomness.next());
	}
}
