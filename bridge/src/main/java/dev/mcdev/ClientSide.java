package dev.mcdev;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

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

	JsonElement reloadAssets(Call call);

	JsonObject performance(Call call);

	void requestStop();
}
