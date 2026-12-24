package dev.mcdev;

import java.io.IOException;

import com.google.gson.JsonElement;

/** What a request may send before its final JSON result. */
public interface Reply {
	/** Sends one PNG, described by the JSON message before it. */
	void image(JsonElement about, byte[] png) throws IOException;

	/** Sends a JSON message on its own. */
	void about(JsonElement about) throws IOException;

	/** Sends the pixels of one video frame and its place in the video. */
	void raw(long index, byte[] pixels) throws IOException;
}
