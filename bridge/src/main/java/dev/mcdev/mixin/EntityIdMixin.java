//? if <26.1 {
/*package dev.mcdev.mixin;

import java.util.concurrent.atomic.AtomicInteger;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcdev.Randomness;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Entity.class)
abstract class EntityIdMixin {
	@WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicInteger;incrementAndGet()I", remap = false))
	private int mcdev$id(AtomicInteger counter, Operation<Integer> original) {
		return Randomness.entityId(counter);
	}
}
*///?}
