//? if <1.20.5 {
/*package dev.mcdev.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.mcdev.Ticks;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerChunkCache.class)
abstract class FrozenChunksMixin {
	/^* Gates mob spawning and random ticks. ^/
	@ModifyExpressionValue(method = "tickChunks", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;isNaturalSpawningAllowed(Lnet/minecraft/world/level/ChunkPos;)Z"))
	private boolean mcdev$chunk(boolean allowed) {
		return allowed && Ticks.ACTIVE.runsNormally();
	}

	@WrapWithCondition(method = "tickChunks", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;tickCustomSpawners(ZZ)V"))
	private boolean mcdev$spawners(ServerLevel level, boolean enemies, boolean friendlies) {
		return Ticks.ACTIVE.runsNormally();
	}
}
*///?}
