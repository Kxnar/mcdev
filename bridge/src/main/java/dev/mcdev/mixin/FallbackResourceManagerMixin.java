package dev.mcdev.mixin;

import java.io.InputStream;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcdev.Substitutions;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FallbackResourceManager.class)
abstract class FallbackResourceManagerMixin {
	@WrapOperation(
			method = {"getResource", "getResourceStack"},
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/PackResources;getResource(Lnet/minecraft/server/packs/PackType;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/server/packs/resources/IoSupplier;"))
	private IoSupplier<InputStream> mcdev$one(PackResources pack, PackType type, Identifier id, Operation<IoSupplier<InputStream>> original) {
		return Substitutions.apply(pack, type, id, original.call(pack, type, id));
	}

	@WrapOperation(
			method = {"listResources", "listPackResources"},
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/PackResources;listResources(Lnet/minecraft/server/packs/PackType;Ljava/lang/String;Ljava/lang/String;Lnet/minecraft/server/packs/PackResources$ResourceOutput;)V"))
	private void mcdev$many(PackResources pack, PackType type, String namespace, String directory, PackResources.ResourceOutput output, Operation<Void> original) {
		PackResources.ResourceOutput substituting = (id, resource) -> output.accept(id, Substitutions.apply(pack, type, id, resource));
		original.call(pack, type, namespace, directory, substituting);
	}
}
