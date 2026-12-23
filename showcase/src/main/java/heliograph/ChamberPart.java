package heliograph;

import java.util.Locale;

import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/** A block that opens up into part of a cage once it belongs to a finished chamber. */
public interface ChamberPart {
	EnumProperty<Shape> SHAPE = EnumProperty.create("shape", Shape.class);

	/** A plain block, a corner, a bar along an axis, or a pane facing along one. */
	enum Shape implements StringRepresentable {
		PLAIN, CORNER, X, Y, Z;

		static Shape along(Direction.Axis axis) {
			return switch (axis) {
				case X -> X;
				case Y -> Y;
				case Z -> Z;
			};
		}

		@Override
		public String getSerializedName() {
			return this.name().toLowerCase(Locale.ROOT);
		}
	}
}
