package dev.mcdev;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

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

	/** Why a finished future failed. */
	public static Throwable of(CompletableFuture<?> failed) {
		try {
			failed.join();
			throw new IllegalStateException("it did not fail");
		} catch (CompletionException e) {
			return e.getCause() == null ? e : e.getCause();
		} catch (CancellationException e) {
			return e;
		}
	}

	public JsonObject toJson() {
		JsonObject error = new JsonObject();
		error.addProperty("code", this.code);
		error.addProperty("message", this.getMessage());
		if (this.detail != null) error.add("detail", this.detail);
		return error;
	}
}
