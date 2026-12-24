package dev.mcdev.mixin;

import java.util.UUID;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.mcdev.Randomness;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Entities take their UUIDs from here. */
@Mixin(Mth.class)
abstract class MthMixin {
	@ModifyReturnValue(method = "createInsecureUUID(Lnet/minecraft/util/RandomSource;)Ljava/util/UUID;", at = @At("RETURN"))
	private static UUID mcdev$unique(UUID original) {
		return Randomness.unique(original);
	}
}
