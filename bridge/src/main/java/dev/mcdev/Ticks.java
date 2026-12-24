//? if <1.20.5 {
/*package dev.mcdev;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/^* What /tick does in later versions, for the ones that came before it. Mixins ask it what may run. ^/
public final class Ticks {
	public static final Ticks ACTIVE = new Ticks();

	private volatile boolean frozen;
	private volatile boolean running = true;
	private volatile float rate = 20;
	private int steps;
	private double carried;

	private Ticks() {
	}

	/^* The start of a server tick. ^/
	public void begin() {
		this.running = !this.frozen || this.steps > 0;
		if (this.steps > 0) this.steps--;
	}

	void reset() {
		this.frozen = false;
		this.running = true;
		this.steps = 0;
		this.rate = 20;
	}

	public boolean runsNormally() {
		return this.running;
	}

	/^* Players, and what they ride, keep moving in a frozen world. ^/
	public boolean mayTick(Entity entity) {
		return this.running || entity instanceof Player || entity.hasPassenger(rider -> rider instanceof Player);
	}

	/^* The length of the next tick. The game counts whole milliseconds, so fractions carry over. ^/
	public long nextMillis() {
		this.carried += 1000.0 / this.rate;
		long whole = (long) this.carried;
		this.carried -= whole;
		return whole;
	}

	boolean isFrozen() {
		return this.frozen;
	}

	void setFrozen(boolean frozen) {
		this.frozen = frozen;
	}

	boolean stepGameIfPaused(int count) {
		if (!this.frozen) return false;
		this.steps = count;
		return true;
	}

	boolean isSteppingForward() {
		return this.steps > 0;
	}

	void stopStepping() {
		this.steps = 0;
	}

	boolean isSprinting() {
		return false;
	}

	float tickrate() {
		return this.rate;
	}

	void setTickRate(float rate) {
		this.rate = rate;
	}
}
*///?}
