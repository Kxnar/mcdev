package dev.mcdev.client;

import java.util.ArrayList;
import java.util.List;

import com.mojang.blaze3d.platform.InputConstants;

/** Keys and buttons one request holds down. Closing it releases them, however the request ended. */
final class Held implements AutoCloseable {
	/** Client thread only. */
	private final List<InputConstants.Key> keys = new ArrayList<>();
	private volatile boolean used;

	void press(InputConstants.Key key) {
		this.used = true;
		this.keys.add(key);
		Input.set(key, true);
	}

	void release(InputConstants.Key key) {
		this.keys.remove(key);
		Input.set(key, false);
	}

	@Override
	public void close() {
		if (!this.used) return;
		ClientBridge.TICK.cleanUp(() -> {
			Input.expect(null);
			for (InputConstants.Key key : Input.reversed(this.keys)) Input.set(key, false);
			this.keys.clear();
		});
	}
}
