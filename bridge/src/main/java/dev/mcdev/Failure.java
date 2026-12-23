package dev.mcdev;

import com.google.gson.JsonObject;

/** A request that failed in a way the caller should see. */
public final class Failure extends RuntimeException {
	public final String code;
	public final JsonObject detail;

	public Failure(String code, String message) {
		this(code, message, null);
	}

	public Failure(String code, String message, JsonObject detail) {
		super(message, null, false, false);
		this.code = code;
		this.detail = detail;
	}

	public static Failure badRequest(String message) {
		return new Failure("bad_request", message);
	}

	public JsonObject toJson() {
		JsonObject error = new JsonObject();
		error.addProperty("code", this.code);
		error.addProperty("message", this.getMessage());
		if (this.detail != null) error.add("detail", this.detail);
		return error;
	}
}
