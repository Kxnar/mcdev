//? if >=26.4 {
package dev.mcdev.client.mixin;

import dev.mcdev.client.Screens;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
abstract class AbstractContainerScreenMixin {
	/** The recipe book slides the whole menu aside. */
	@Inject(method = {"updateScreenPositions", "setSlotWidgets"}, at = @At("RETURN"))
	private void mcdev$moved(CallbackInfo info) {
		Screens.changed();
	}
}
//?}
