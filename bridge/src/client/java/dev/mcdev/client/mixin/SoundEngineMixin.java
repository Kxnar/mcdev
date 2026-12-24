package dev.mcdev.client.mixin;

import dev.mcdev.client.Sounds;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
//? if >=1.21.11 {
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?} else
/*import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;*/

@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	/** The end, because the game picks one of a sound's files on the way. */
	@Inject(method = "play", at = @At("RETURN"))
	//? if >=1.21.11 {
	private void mcdev$played(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> info) {
	//?} else
	/*private void mcdev$played(SoundInstance sound, CallbackInfo info) {*/
		Sounds.played(sound);
	}
}
