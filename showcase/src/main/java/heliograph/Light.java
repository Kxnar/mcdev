package heliograph;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** A colour of light, and what a kiln does with it: faster colours cost more light per item. */
public enum Light {
	WHITE(0xFFFFF1C4, 1, 4),
	AMBER(0xFFFFA62B, 1, 2),
	CYAN(0xFF35D6E6, 2, 6),
	VIOLET(0xFFB26BFF, 4, 16);

	private static final Light[] ALL = values();

	/** ARGB. */
	public final int color;
	/** Smelting progress per tick. */
	public final int speed;
	/** Lumens per tick. */
	public final int cost;

	Light(int color, int speed, int cost) {
		this.color = color;
		this.speed = speed;
		this.cost = cost;
	}

	public static Light at(int index) {
		return ALL[Math.floorMod(index, ALL.length)];
	}

	/** The next colour a lens can make. White is only sunlight. */
	public Light nextLens() {
		return this == VIOLET ? AMBER : at(this.ordinal() + 1);
	}

	public String id() {
		return this.name().toLowerCase(Locale.ROOT);
	}

	public Component text() {
		return Component.translatable("light.heliograph." + this.id());
	}
}
