package dev.mcdev.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.mcdev.GameClock;
import dev.mcdev.Trace;
import dev.mcdev.World;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.profiling.ProfilerFiller;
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

	//? if >=1.21.11 {
	@Inject(method = "processPacketsAndTick", at = @At("RETURN"))
	//?} else
	/*@Inject(method = "runServer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;tickServer(Ljava/util/function/BooleanSupplier;)V", shift = At.Shift.AFTER))*/
	private void mcdev$endTick(CallbackInfo info) {
		World.endTick((MinecraftServer) (Object) this);
	}

	@Inject(method = "tickServer", at = @At("HEAD"))
	private void mcdev$beginWork(CallbackInfo info) {
		World.beginWork();
	}

	@Inject(method = "tickServer", at = @At("RETURN"))
	private void mcdev$endWork(CallbackInfo info) {
		World.endWork();
	}

	/** Chunks being unloaded can use up a tick's spare time by trying again and again. With a held clock that would never end. */
	@ModifyReturnValue(method = "haveTime", at = @At("RETURN"))
	private boolean mcdev$haveTime(boolean original) {
		return original && !(GameClock.held() && World.workedLong());
	}

	//? if >=1.21.11 {
	@ModifyReturnValue(method = "createProfiler", at = @At("RETURN"))
	//?} else
	/*@ModifyExpressionValue(method = "startMetricsRecordingTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/profiling/SingleTickProfiler;decorateFiller(Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/util/profiling/SingleTickProfiler;)Lnet/minecraft/util/profiling/ProfilerFiller;"))*/
	private ProfilerFiller mcdev$trace(ProfilerFiller original) {
		return Trace.wrap("server", original);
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
