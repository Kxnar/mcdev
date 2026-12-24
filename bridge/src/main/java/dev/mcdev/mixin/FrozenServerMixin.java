//? if <1.20.5 {
/*package dev.mcdev.mixin;

import java.util.function.BooleanSupplier;

import dev.mcdev.Ticks;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class FrozenServerMixin {
	@Inject(method = "tickServer", at = @At("HEAD"))
	private void mcdev$begin(BooleanSupplier haveTime, CallbackInfo info) {
		Ticks.ACTIVE.begin();
	}

	/^* When the next tick is due. The two earlier uses only work out how far behind the server is. ^/
	@ModifyConstant(method = "runServer", constant = @Constant(longValue = 50, ordinal = 2))
	private long mcdev$rate(long vanilla) {
		return Ticks.ACTIVE.nextMillis();
	}
}
*///?}
