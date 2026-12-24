package dev.mcdev.mixin;

import dev.mcdev.WorldEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
abstract class ServerLevelMixin {
	//? if >=1.21.11 {
	@Inject(method = "updatePOIOnBlockStateChange", at = @At("HEAD"))
	//?} else
	/*@Inject(method = "onBlockStateChange", at = @At("HEAD"))*/
	private void mcdev$block(BlockPos pos, BlockState from, BlockState to, CallbackInfo info) {
		WorldEvents.block((ServerLevel) (Object) this, pos, from, to);
	}
}
