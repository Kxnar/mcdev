package dev.mcdev;

import java.io.IOException;

import com.google.gson.JsonElement;

/** What a request may send before its final JSON result. */
public interface Reply {
	/** Sends one PNG, described by the JSON message before it. */
	void image(JsonElement about, byte[] png) throws IOException;
}
