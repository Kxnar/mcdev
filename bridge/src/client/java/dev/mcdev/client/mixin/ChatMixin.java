package dev.mcdev.client.mixin;

import dev.mcdev.client.Screens;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.llamalad7.mixinextras.sugar.Local;

@Mixin(ChatComponent.class)
abstract class ChatMixin {
	//? if >=26.1 {
	@Inject(method = "addMessage", at = @At("HEAD"))
	//?} else
	/*@Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/GuiMessageTag;)V", at = @At("HEAD"))*/
	private void mcdev$message(CallbackInfo info, @Local(argsOnly = true) Component text) {
		Screens.message("chat", text);
	}
}
