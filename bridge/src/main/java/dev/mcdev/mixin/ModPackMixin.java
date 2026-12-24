//? if <1.20.5 {
/*package dev.mcdev.mixin;

import java.io.InputStream;

import dev.mcdev.Substitutions;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/^* Fabric API used to put every mod into one group pack, which hides them from the resource manager. ^/
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.resource.loader.ModNioResourcePack")
abstract class ModPackMixin {
	@Inject(method = "getResource", at = @At("RETURN"), cancellable = true)
	private void mcdev$one(PackType type, Identifier id, CallbackInfoReturnable<IoSupplier<InputStream>> info) {
		IoSupplier<InputStream> original = info.getReturnValue(), replaced = Substitutions.apply((PackResources) (Object) this, type, id, original);
		if (replaced != original) info.setReturnValue(replaced);
	}

	@ModifyVariable(method = "listResources", at = @At("HEAD"), argsOnly = true)
	private PackResources.ResourceOutput mcdev$many(PackResources.ResourceOutput output, PackType type) {
		return (id, resource) -> output.accept(id, Substitutions.apply((PackResources) (Object) this, type, id, resource));
	}
}
*///?}
