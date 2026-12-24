package dev.mcdev;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;

/** What the client entrypoint adds. Absent on a dedicated server, which must not load client classes. */
public interface ClientSide {
	GameThread thread();

	JsonObject summary(Call call);

	void awaitReady(Call call);

	JsonElement state(Call call, String target);

	JsonElement tree(Call call);

	JsonElement act(Call call);

	JsonElement screenshot(Call call, Reply reply) throws Exception;

	JsonElement awaitScreen(Call call);

	JsonElement awaitFrames(Call call);

	/** Draws what frames left out meanwhile would have prepared. */
	void warmUp(Call call);

	JsonElement reloadAssets(Call call);

	JsonObject performance(Call call);

	void seed(Call call, int seed);

	boolean paused();

	/** What the client knows of a player's game mode, or null. */
	GameType gameMode(Player player);

	void requestStop();
}
