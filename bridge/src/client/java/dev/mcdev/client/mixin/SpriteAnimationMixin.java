package dev.mcdev.client.mixin;

import dev.mcdev.client.ClientBridge;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Textures move on their own count of ticks. After a seed they all start from their first frame. */
//? if >=1.21.11 {
@Mixin(SpriteContents.AnimationState.class)
//?} else
/*@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$Ticker")*/
abstract class SpriteAnimationMixin {
	@Shadow
	int frame;
	@Shadow
	int subFrame;
	@Shadow
	@Final
	SpriteContents.AnimatedTexture animationInfo;
	@Unique
	private int mcdev$restarts;

	//? if >=1.21.11 {
	@Inject(method = "tick", at = @At("HEAD"))
	//?} else
	/*@Inject(method = "tickAndUpload", at = @At("HEAD"))*/
	private void mcdev$restart(CallbackInfo info) {
		if (this.mcdev$restarts == ClientBridge.restarts) return;
		this.mcdev$restarts = ClientBridge.restarts;
		// The last frame is over, so this tick shows the first.
		this.frame = this.animationInfo.frames.size() - 1;
		this.subFrame = 1 << 20;
	}
}
