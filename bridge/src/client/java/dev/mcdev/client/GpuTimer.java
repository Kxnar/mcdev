package dev.mcdev.client;

import dev.mcdev.Timings;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/**
 * How long the graphics card worked on each frame. It stamps the start and the end instead of timing a
 * span, because the game may be timing one of its own and OpenGL allows only one. Render thread only.
 */
final class GpuTimer {
	/** Frames whose results have not arrived yet. */
	private static final int PENDING = 8;

	private static int[] queries;
	private static boolean unavailable;
	private static int next, oldest;
	private static boolean open;

	private GpuTimer() {
	}

	private static boolean available() {
		if (unavailable) return false;
		if (queries != null) return true;
		try {
			unavailable = !GL.getCapabilities().OpenGL33;
		} catch (IllegalStateException e) {
			// The game is drawing with something other than OpenGL.
			unavailable = true;
		}
		if (unavailable) return false;
		queries = new int[PENDING * 2];
		GL15.glGenQueries(queries);
		return true;
	}

	static void mark(boolean begins, Timings into) {
		if (!available()) return;
		int slot = next % PENDING * 2;
		if (begins) {
			collect(into);
			// A driver this far behind gets a frame's rest.
			if (next - oldest >= PENDING) return;
			GL33.glQueryCounter(queries[slot], GL33.GL_TIMESTAMP);
			open = true;
		} else if (open) {
			GL33.glQueryCounter(queries[slot + 1], GL33.GL_TIMESTAMP);
			open = false;
			next++;
		}
	}

	private static void collect(Timings into) {
		while (oldest < next) {
			int slot = oldest % PENDING * 2;
			if (GL15.glGetQueryObjecti(queries[slot + 1], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) return;
			long took = GL33.glGetQueryObjecti64(queries[slot + 1], GL15.GL_QUERY_RESULT) - GL33.glGetQueryObjecti64(queries[slot], GL15.GL_QUERY_RESULT);
			if (took >= 0) into.add(took);
			oldest++;
		}
	}
}
