package fixture.mixin;

import fixture.Clicks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Handles clicks itself, the way mods with their own interactions do. The priority puts it before mixins that name none. */
@Mixin(value = Minecraft.class, priority = 500)
abstract class MinecraftMixin {
	@Shadow
	private int rightClickDelay;

	@Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
	private void fixture$use(CallbackInfo info) {
		if (Clicks.take.equals("nothing")) return;
		Clicks.used++;
		if (!Clicks.take.equals("without delay")) this.rightClickDelay = 4;
		info.cancel();
	}

	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
	private void fixture$attack(CallbackInfoReturnable<Boolean> info) {
		if (Clicks.take.equals("nothing")) return;
		Clicks.attacked++;
		info.setReturnValue(true);
	}

	/** Reads the key before the game does. */
	@Inject(method = "handleKeybinds", at = @At("HEAD"))
	private void fixture$keys(CallbackInfo info) {
		if (!Clicks.take.equals("keys")) return;
		while (((Minecraft) (Object) this).options.keyUse.consumeClick()) Clicks.used++;
		while (((Minecraft) (Object) this).options.keyAttack.consumeClick()) Clicks.attacked++;
	}
}
