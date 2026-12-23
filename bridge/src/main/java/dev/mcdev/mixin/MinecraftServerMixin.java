package dev.mcdev.mixin;

import dev.mcdev.World;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
	@Unique
	private boolean mcdev$saved;

	@Inject(method = "loadLevel", at = @At("RETURN"))
	private void mcdev$started(CallbackInfo info) {
		World.started((MinecraftServer) (Object) this);
	}

	@Inject(method = "processPacketsAndTick", at = @At("RETURN"))
	private void mcdev$endTick(CallbackInfo info) {
		World.endTick((MinecraftServer) (Object) this);
	}

	@Inject(method = "saveAllChunks", at = @At("RETURN"))
	private void mcdev$saved(CallbackInfoReturnable<Boolean> info) {
		this.mcdev$saved = info.getReturnValue();
	}

	@Inject(method = "stopServer", at = @At("HEAD"))
	private void mcdev$stopping(CallbackInfo info) {
		this.mcdev$saved = false;
		World.stopping((MinecraftServer) (Object) this);
	}

	@Inject(method = "stopServer", at = @At("RETURN"))
	private void mcdev$stopped(CallbackInfo info) {
		World.stopped((MinecraftServer) (Object) this, this.mcdev$saved);
	}
}
