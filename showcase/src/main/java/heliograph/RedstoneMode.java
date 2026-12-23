package heliograph;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** When a kiln may work. */
public enum RedstoneMode {
	ALWAYS, POWERED, UNPOWERED;

	private static final RedstoneMode[] ALL = values();

	public static RedstoneMode at(int index) {
		return ALL[Math.floorMod(index, ALL.length)];
	}

	public boolean allows(boolean signal) {
		return this == ALWAYS || this == POWERED == signal;
	}

	public String id() {
		return this.name().toLowerCase(Locale.ROOT);
	}

	public Component text() {
		return Component.translatable("redstone_mode.heliograph." + this.id());
	}
}
