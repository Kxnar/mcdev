package dev.mcdev.client.mixin;

import java.nio.IntBuffer;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.audio.Library;
import dev.mcdev.client.Audio;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Gives a hidden game a sound device in memory. */
@Mixin(Library.class)
abstract class LibraryMixin {
	@WrapOperation(method = "tryOpenDevice", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcOpenDevice(Ljava/lang/CharSequence;)J", remap = false))
	private static long mcdev$open(CharSequence name, Operation<Long> original) {
		long device = Audio.open();
		return device == 0 ? original.call(name) : device;
	}

	//? if <1.21.11 {
	/*/^* Only a device that plays has this to set. ^/
	@WrapOperation(method = "setHrtf", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/SOFTHRTF;alcResetDeviceSOFT(JLjava/nio/IntBuffer;)Z", remap = false))
	private boolean mcdev$reset(long device, IntBuffer attributes, Operation<Boolean> original) {
		return Audio.owns(device) || original.call(device, attributes);
	}
	*///?}

	@WrapOperation(method = "init", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcCreateContext(JLjava/nio/IntBuffer;)J", remap = false))
	private long mcdev$create(long device, IntBuffer attributes, Operation<Long> original) {
		if (!Audio.owns(device)) return original.call(device, attributes);
		long context = original.call(device, Audio.attributes(attributes));
		if (context != 0) Audio.begin(device);
		return context;
	}

	@WrapOperation(method = "cleanup", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/ALC10;alcCloseDevice(J)Z", remap = false))
	private boolean mcdev$close(long device, Operation<Boolean> original) {
		Audio.end(device);
		return original.call(device);
	}
}
