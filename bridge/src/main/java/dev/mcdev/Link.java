package dev.mcdev;

import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The local socket. Each connection carries one request: a 4-byte length and JSON. The reply is a
 * series of messages, each a 4-byte length, a kind byte and a body, ending with the JSON result.
 */
final class Link {
	private static final int REQUEST_LIMIT = 256 * 1024;
	private static final int CONNECTION_LIMIT = 32;
	private static final byte JSON = 'J', PNG = 'P', RAW = 'R', SOUND = 'A';

	interface Handler {
		JsonElement handle(Call call, Reply reply) throws Exception;
	}

	private final ServerSocketChannel server;
	private final Semaphore connections = new Semaphore(CONNECTION_LIMIT);
	private final Handler handler;

	/** The run lock must be held, so a socket file nobody answers is a leftover. */
	Link(Path path, Handler handler) throws IOException {
		this.handler = handler;
		UnixDomainSocketAddress address = UnixDomainSocketAddress.of(path);
		if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
			boolean answered;
			try (SocketChannel probe = SocketChannel.open(StandardProtocolFamily.UNIX)) {
				answered = probe.connect(address);
			} catch (IOException stale) {
				answered = false;
			}
			if (answered) throw new IOException("another process is listening on " + path);
			Files.delete(path);
		}
		this.server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
		this.server.bind(address);
		GameThread.start("mcdev socket", this::accept);
	}

	private void accept() {
		while (this.server.isOpen()) {
			try {
				SocketChannel channel = this.server.accept();
				GameThread.start("mcdev request", () -> this.serve(channel));
			} catch (IOException e) {
				if (this.server.isOpen()) Bridge.LOGGER.warn("Could not accept a connection", e);
			}
		}
	}

	void close() {
		try {
			this.server.close();
		} catch (IOException e) {
			Bridge.LOGGER.warn("Could not close the socket", e);
		}
	}

	private void serve(SocketChannel channel) {
		try (channel) {
			if (!this.connections.tryAcquire()) {
				send(channel, JSON, encode(failure(new Failure("busy", "too many open requests"))));
				return;
			}
			try {
				this.serveOne(channel);
			} finally {
				this.connections.release();
			}
		} catch (IOException e) {
			Bridge.LOGGER.debug("Connection ended early", e);
		} catch (Throwable t) {
			Bridge.LOGGER.error("Request failed", t);
		}
	}

	private void serveOne(SocketChannel channel) throws IOException {
		Call[] active = new Call[1];
		JsonObject message;
		try {
			Call call = parse(read(channel));
			active[0] = call;
			// A caller that hangs up no longer wants the action. Reading is the only way to notice.
			GameThread.start("mcdev hang-up watch", () -> watch(channel, call));
			try {
				message = new JsonObject();
				message.add("result", this.handler.handle(call, new Reply() {
					@Override
					public void image(JsonElement about, byte[] png) throws IOException {
						this.about(about);
						send(channel, PNG, png);
					}

					@Override
					public void about(JsonElement about) throws IOException {
						send(channel, JSON, encode(about));
					}

					@Override
					public void sound(byte[] pcm) throws IOException {
						send(channel, SOUND, pcm);
					}

					@Override
					public void raw(long index, byte[] pixels) throws IOException {
						ByteBuffer head = ByteBuffer.allocate(13).putInt(8 + pixels.length).put(RAW).putLong(index).flip();
						while (head.hasRemaining()) channel.write(head);
						ByteBuffer body = ByteBuffer.wrap(pixels);
						while (body.hasRemaining()) channel.write(body);
					}
				}));
			} finally {
				call.finish();
			}
		} catch (Failure failure) {
			message = failure(failure);
		} catch (EOFException e) {
			return;
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			Bridge.LOGGER.error("Request failed", e);
			message = failure(new Failure("internal_error", e.toString()));
		}
		if (active[0] != null && active[0].cancelled()) return;
		send(channel, JSON, encode(message));
		if (active[0] != null) Shutdown.replySent(active[0]);
	}

	/** Nothing follows the request, so the only thing left to read is the end of the connection. */
	private static void watch(SocketChannel channel, Call call) {
		try {
			channel.read(ByteBuffer.allocate(1));
		} catch (IOException closed) {
			// Closed by us after the reply, or broken by the caller.
		}
		call.cancel();
	}

	private static Call parse(byte[] body) {
		try {
			JsonObject request = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
			String tool = request.get("tool").getAsString();
			JsonObject args = request.getAsJsonObject("args");
			long timeout = request.get("timeout_ms").getAsLong();
			if (timeout < 1 || timeout > 3_600_000) throw Failure.badRequest("timeout_ms must be between 1 and 3600000");
			return new Call(tool, new Args(args), timeout);
		} catch (JsonParseException | IllegalStateException | NullPointerException | ClassCastException | NumberFormatException e) {
			throw Failure.badRequest("malformed request");
		}
	}

	private static JsonObject failure(Failure failure) {
		JsonObject message = new JsonObject();
		message.add("error", failure.toJson());
		return message;
	}

	private static byte[] encode(JsonElement json) {
		return json.toString().getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] read(SocketChannel channel) throws IOException {
		int length = fill(channel, 4).getInt();
		if (length < 2 || length > REQUEST_LIMIT) throw Failure.badRequest("request is too large");
		return fill(channel, length).array();
	}

	private static ByteBuffer fill(SocketChannel channel, int size) throws IOException {
		ByteBuffer buffer = ByteBuffer.allocate(size);
		while (buffer.hasRemaining()) {
			if (channel.read(buffer) < 0) throw new EOFException();
		}
		return buffer.flip();
	}

	private static void send(SocketChannel channel, byte kind, byte[] body) throws IOException {
		ByteBuffer buffer = ByteBuffer.allocate(5 + body.length).putInt(body.length).put(kind).put(body).flip();
		while (buffer.hasRemaining()) channel.write(buffer);
	}
}
