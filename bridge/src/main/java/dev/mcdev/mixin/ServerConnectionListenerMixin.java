package dev.mcdev.mixin;

import java.io.IOException;
import java.net.InetAddress;

import dev.mcdev.Bridge;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Refuses to listen anywhere but loopback. Opening a client's world to LAN binds every interface, so it fails here too. */
@Mixin(ServerConnectionListener.class)
abstract class ServerConnectionListenerMixin {
	@Inject(method = "startTcpServerListener", at = @At("HEAD"))
	private void mcdev$loopbackOnly(InetAddress address, int port, CallbackInfo info) throws IOException {
		if (Bridge.ACTIVE && (address == null || !address.isLoopbackAddress())) {
			throw new IOException("mcdev only allows a test server on 127.0.0.1, not " + (address == null ? "all interfaces" : address.getHostAddress()));
		}
	}
}
