package dev.mcdev.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcdev.Args;
import dev.mcdev.Bridge;
import dev.mcdev.World;
import dev.mcdev.Reads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

/** What a player would hear, whether or not anything reaches a speaker. Client thread only. */
public final class Sounds {
	private Sounds() {
	}

	/** Called by a mixin after the game tried to play something. */
	public static void played(SoundInstance sound) {
		Minecraft minecraft = Minecraft.getInstance();
		// A silent entity, for one, asks for sounds that are not meant to play.
		if (!Bridge.ACTIVE || !minecraft.isSameThread() || minecraft.level == null || !World.loaded() || !sound.canPlaySound()) return;
		Sound file = ClientMc.soundFile(sound);
		if (file != null && file.getLocation().getPath().equals("intentionally_empty")) return;
		Bridge.EVENTS.add("sound", "client", minecraft.level.getGameTime(), describe(sound, file));
	}

	private static JsonObject describe(SoundInstance sound, Sound file) {
		WeighedSoundEvents entry = Minecraft.getInstance().getSoundManager().getSoundEvent(ClientMc.soundId(sound));
		JsonObject out = new JsonObject();
		out.addProperty("id", ClientMc.soundId(sound).toString());
		out.addProperty("category", sound.getSource().getName());
		if (entry != null && entry.getSubtitle() != null) out.addProperty("subtitle", entry.getSubtitle().getString());
		Vec3 pos = new Vec3(sound.getX(), sound.getY(), sound.getZ());
		// Interface sounds and music have no place in the world.
		boolean everywhere = sound.isRelative() || sound.getAttenuation() == SoundInstance.Attenuation.NONE;
		if (!everywhere) out.add("pos", Reads.vec(pos));
		if (file == null) {
			out.addProperty("problem", entry == null ? "no sounds.json has an entry for it" : "none of the files in its sounds.json entry exist");
			return out;
		}
		// The game draws one of the entry's files each time.
		out.addProperty("file", file.getPath().toString());
		if (entry != null && entry.list.size() > 1) out.addProperty("choices", entry.list.size());
		float volume = sound.getVolume();
		out.addProperty("volume", World.round(volume));
		out.addProperty("pitch", World.round(sound.getPitch()));
		if (sound.isLooping()) out.addProperty("looping", true);
		if (!everywhere) {
			double distance = pos.distanceTo(ClientMc.cameraPosition());
			double range = Math.max(volume, 1) * file.getAttenuationDistance();
			out.addProperty("distance", World.round(distance));
			if (distance >= range) out.addProperty("problem", "too far away, it carries " + World.round(range) + " blocks");
		}
		if (volume <= 0 && !sound.canStartSilent() && sound.getSource() != SoundSource.MUSIC) out.addProperty("problem", "its volume is 0");
		return out;
	}

	static JsonObject read(Args args) {
		SoundEngine engine = Minecraft.getInstance().getSoundManager().soundEngine;
		String id = args.has("id") ? args.id("id").toString() : null;
		JsonObject out = Reads.observed(ClientBridge.inWorld().level);
		if (engine.loaded) {
			JsonArray playing = new JsonArray();
			engine.instanceToChannel.forEach((sound, channel) -> {
				if (channel.isStopped() || id != null && !id.equals(ClientMc.soundId(sound).toString())) return;
				playing.add(describe(sound, ClientMc.soundFile(sound)));
			});
			out.add("playing", playing);
		} else {
			out.addProperty("playing_unknown", "the game found no sound device to play on");
		}
		JsonObject recent = Bridge.EVENTS.sounds(id, args.string("after", null), args.integer("limit", 1, 1000, 20));
		out.add("recent", recent.remove("events"));
		recent.entrySet().forEach(entry -> out.add(entry.getKey(), entry.getValue()));
		return out;
	}
}
