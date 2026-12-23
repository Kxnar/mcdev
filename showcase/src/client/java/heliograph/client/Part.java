package heliograph.client;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** Something drawn by hand. Drawing, tooltips, clicks and {@link DevTree} all use the same position. */
record Part(String id, String role, Component text, @Nullable Number value, @Nullable Number max, int x, int y, int width, int height) {
	boolean contains(double px, double py) {
		return px >= this.x && py >= this.y && px < this.x + this.width && py < this.y + this.height;
	}

	/** What share of the length is filled. */
	int filled(int length) {
		if (this.value == null || this.max == null || this.max.intValue() <= 0) return 0;
		return Math.clamp((long) length * this.value.intValue() / this.max.intValue(), 0, length);
	}

	Map<String, Object> describe() {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", "heliograph:" + this.id);
		out.put("role", this.role);
		out.put("text", this.text.getString());
		if (this.value != null) out.put("value", this.value);
		if (this.max != null) out.put("max", this.max);
		out.put("bounds", new int[] {this.x, this.y, this.width, this.height});
		return out;
	}
}
