package dev.mcdev.mixin;

import dev.mcdev.WorldEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
	@Inject(method = "take", at = @At("HEAD"))
	private void mcdev$pickup(Entity taken, int count, CallbackInfo info) {
		WorldEvents.pickup((LivingEntity) (Object) this, taken, count);
	}

	//? if >=1.21.11 {
	@Inject(method = "hurtServer", at = @At("RETURN"))
	private void mcdev$damage(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> info) {
	//?} else {
	/*@Inject(method = "hurt", at = @At("RETURN"))
	private void mcdev$damage(DamageSource source, float amount, CallbackInfoReturnable<Boolean> info) {
	*///?}
		if (info.getReturnValue()) WorldEvents.damage((LivingEntity) (Object) this, source, amount);
	}
}
