package dev.mcdev.client.mixin;

import dev.mcdev.client.Stepper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.20.5 {
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
//?} else {
/*import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPingPacket;
*///?}

//? if >=1.20.5 {
@Mixin(ClientCommonPacketListenerImpl.class)
//?} else
/*@Mixin(ClientPacketListener.class)*/
abstract class PingMixin {
	/** Off the client thread the game leaves this method early to try again there, so its end is only reached on it. */
	@Inject(method = "handlePing", at = @At("RETURN"))
	private void mcdev$fence(ClientboundPingPacket packet, CallbackInfo info) {
		Stepper.fence(packet.getId());
	}
}
