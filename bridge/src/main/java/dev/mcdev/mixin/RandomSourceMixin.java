package dev.mcdev.mixin;

import dev.mcdev.Randomness;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The one kind of generator that takes its seed from elsewhere. */
@Mixin(RandomSource.class)
interface RandomSourceMixin {
	//? if >=26.1 {
	@Inject(method = "createThreadLocalInstance()Lnet/minecraft/util/RandomSource;", at = @At("HEAD"), cancellable = true)
	//?} else
	/*@Inject(method = "createNewThreadLocalInstance", at = @At("HEAD"), cancellable = true)*/
	private static void mcdev$seeded(CallbackInfoReturnable<RandomSource> info) {
		if (Randomness.seeded()) info.setReturnValue(RandomSource.create(Randomness.next()));
	}
}
