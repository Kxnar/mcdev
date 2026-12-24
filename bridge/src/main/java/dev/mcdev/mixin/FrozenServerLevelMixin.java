//? if <1.20.5 {
/*package dev.mcdev.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.mcdev.Ticks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.raid.Raids;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/^* Skips the same parts of a tick that later versions skip in a frozen world. ^/
@Mixin(ServerLevel.class)
abstract class FrozenServerLevelMixin {
	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/border/WorldBorder;tick()V"))
	private boolean mcdev$border(WorldBorder border) {
		return Ticks.ACTIVE.runsNormally();
	}

	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/ticks/LevelTicks;tick(JILjava/util/function/BiConsumer;)V"))
	private boolean mcdev$scheduled(LevelTicks<?> ticks, long time, int limit, java.util.function.BiConsumer<?, ?> run) {
		return Ticks.ACTIVE.runsNormally();
	}

	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/raid/Raids;tick()V"))
	private boolean mcdev$raids(Raids raids) {
		return Ticks.ACTIVE.runsNormally();
	}

	@WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/dimension/end/EndDragonFight;tick()V"))
	private boolean mcdev$dragon(EndDragonFight fight) {
		return Ticks.ACTIVE.runsNormally();
	}

	@Inject(method = {"advanceWeatherCycle", "tickTime", "runBlockEvents"}, at = @At("HEAD"), cancellable = true)
	private void mcdev$world(CallbackInfo info) {
		if (!Ticks.ACTIVE.runsNormally()) info.cancel();
	}

	@Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
	private void mcdev$entity(Entity entity, CallbackInfo info) {
		if (!Ticks.ACTIVE.mayTick(entity)) info.cancel();
	}
}
*///?}
