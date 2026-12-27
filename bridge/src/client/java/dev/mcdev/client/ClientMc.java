package dev.mcdev.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Consumer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.mcdev.Terrain;
import dev.mcdev.World;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.particle.SpellParticle;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.phys.Vec3;
//? if >=1.21.11 {
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
//?}
//? if >=26.4 {
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
//?}

/** What the client calls differently from one supported version to the next. Client thread only. */
final class ClientMc {
	private ClientMc() {
	}

	private static Minecraft minecraft() {
		return Minecraft.getInstance();
	}

	// Screens.

	static Screen screen() {
		//? if >=26.2 {
		return minecraft().gui.screen();
		//?} else
		/*return minecraft().screen;*/
	}

	static void setScreen(Screen screen) {
		//? if >=26.2 {
		minecraft().gui.setScreen(screen);
		//?} else
		/*minecraft().setScreen(screen);*/
	}

	static Overlay overlay() {
		//? if >=26.2 {
		return minecraft().gui.overlay();
		//?} else
		/*return minecraft().getOverlay();*/
	}

	static boolean visible(AbstractWidget widget) {
		//? if >=26.4 {
		return widget.isVisible();
		//?} else
		/*return widget.visible;*/
	}

	/** A slot and where it is drawn. */
	record SlotBox(Slot slot, int x, int y, int width, int height) {
	}

	private static void slotsBelow(net.minecraft.client.gui.components.events.ContainerEventHandler parent, List<SlotBox> found) {
		//? if >=26.4 {
		for (var child : parent.children()) {
			if (child instanceof SlotWidget slot) found.add(new SlotBox(slot.slot(), slot.getX(), slot.getY(), slot.getWidth(), slot.getHeight()));
			else if (child instanceof net.minecraft.client.gui.components.events.ContainerEventHandler nested) slotsBelow(nested, found);
		}
		//?}
	}

	static List<SlotBox> slots(Screen screen) {
		List<SlotBox> found = new java.util.ArrayList<>();
		//? if >=26.4 {
		slotsBelow(screen, found);
		//?} else {
		/*if (screen instanceof AbstractContainerScreen<?> container) {
			for (Slot slot : container.getMenu().slots) found.add(new SlotBox(slot, container.leftPos + slot.x, container.topPos + slot.y, 16, 16));
		}
		*///?}
		return found;
	}

	/** Slots are widgets since 26.4, and already listed as slots. */
	static boolean isSlotWidget(Object widget) {
		//? if >=26.4 {
		return widget instanceof SlotWidget || widget instanceof net.minecraft.client.gui.components.inventory.SlotGroup;
		//?} else
		/*return false;*/
	}

	static Slot hoveredSlot(AbstractContainerScreen<?> screen) {
		//? if >=26.4 {
		SlotWidget hovered = screen.getHoveredSlot();
		return hovered == null ? null : hovered.slot();
		//?} else
		/*return screen.hoveredSlot;*/
	}

	static String section(Slot slot) {
		//? if >=26.4 {
		return slot.getSection().name().toLowerCase(java.util.Locale.ROOT);
		//?} else {
		/*if (!(slot.container instanceof net.minecraft.world.entity.player.Inventory)) return slot instanceof net.minecraft.world.inventory.ResultSlot ? "result" : "container";
		int index = slot.getContainerSlot();
		return index < 9 ? "hotbar" : index < 36 ? "inventory" : "equipment";
		*///?}
	}

	static List<Renderable> renderables(Screen screen) {
		return screen.renderables;
	}

	// Sounds.

	static Identifier soundId(SoundInstance sound) {
		//? if >=1.21.11 {
		return sound.getIdentifier();
		//?} else
		/*return sound.getLocation();*/
	}

	/** The file the game picked for a sound it tried to play, or null if there is none. */
	static Sound soundFile(SoundInstance sound) {
		//? if >=26.4 {
		try {
			return sound.getSound();
		} catch (NullPointerException unresolved) {
			return null;
		}
		//?} else {
		/*// Without a sound device the game does not get as far as picking one.
		if (sound.getSound() == null) sound.resolve(minecraft().getSoundManager());
		return sound.getSound() == net.minecraft.client.sounds.SoundManager.EMPTY_SOUND ? null : sound.getSound();
		*///?}
	}

	// Input.

	static long window() {
		//? if >=1.21.11 {
		return minecraft().getWindow().handle();
		//?} else
		/*return minecraft().getWindow().getWindow();*/
	}

	static boolean isKeyboard(InputConstants.Key key) {
		//? if >=26.4 {
		return key.getType() == InputConstants.Type.KEYBOARD;
		//?} else
		/*return key.getType() == InputConstants.Type.KEYSYM;*/
	}

	static KeyMapping mapping(String name) {
		//? if >=1.21.11 {
		return KeyMapping.get(name);
		//?} else
		/*return KeyMapping.ALL.get(name);*/
	}

	/** Buttons count from 0 in GLFW and from 1 in SDL, in a different order. */
	static int button(String name) {
		//? if >=26.4 {
		return name.equals("left") ? 1 : name.equals("middle") ? 2 : 3;
		//?} else
		/*return name.equals("left") ? 0 : name.equals("middle") ? 2 : 1;*/
	}

	static int modifiers(boolean shift, boolean control, boolean alt) {
		//? if >=26.4 {
		return (shift ? 3 : 0) | (control ? 192 : 0) | (alt ? 768 : 0);
		//?} else
		/*return (shift ? 1 : 0) | (control ? 2 : 0) | (alt ? 4 : 0);*/
	}

	static void mouseButton(int button, int modifiers, boolean down) {
		//? if >=1.21.11 {
		minecraft().mouseHandler.onButton(window(), new MouseButtonInfo(button, modifiers), down ? 1 : 0);
		//?} else
		/*minecraft().mouseHandler.onPress(window(), button, down ? 1 : 0, modifiers);*/
	}

	static void key(int key, int modifiers, boolean down) {
		//? if >=26.4 {
		int keycode = org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyFromScancode(key, (short) 0, false);
		minecraft().keyboardHandler.keyPress(window(), down ? 1 : 0, new KeyEvent(key, keycode, modifiers, false));
		//?} else if >=1.21.11 {
		/*minecraft().keyboardHandler.keyPress(window(), down ? 1 : 0, new KeyEvent(key, org.lwjgl.glfw.GLFW.glfwGetKeyScancode(key), modifiers));
		*///?} else
		/*minecraft().keyboardHandler.keyPress(window(), key, org.lwjgl.glfw.GLFW.glfwGetKeyScancode(key), down ? 1 : 0, modifiers);*/
	}

	static void text(int point) {
		//? if >=26.4 {
		minecraft().keyboardHandler.textInput(window(), Character.toString(point));
		//?} else if >=26.1 {
		/*minecraft().keyboardHandler.charTyped(window(), new net.minecraft.client.input.CharacterEvent(point));
		*///?} else if >=1.21.11 {
		/*minecraft().keyboardHandler.charTyped(window(), new net.minecraft.client.input.CharacterEvent(point, 0));
		*///?} else
		/*minecraft().keyboardHandler.charTyped(window(), point, 0);*/
	}

	static void movePointer(double x, double y) {
		//? if >=26.4 {
		minecraft().mouseHandler.onMove(window(), x, y, 0, 0);
		//?} else
		/*minecraft().mouseHandler.onMove(window(), x, y);*/
	}

	static double[] pointer() {
		Window window = minecraft().getWindow();
		//? if >=1.21.11 {
		return new double[] {minecraft().mouseHandler.getScaledXPos(window), minecraft().mouseHandler.getScaledYPos(window)};
		//?} else {
		/*return new double[] {
				minecraft().mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth(),
				minecraft().mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight()};
		*///?}
	}

	static void forgetLastClick() {
		//? if >=1.21.11 {
		minecraft().mouseHandler.lastClick = null;
		//?} else
		/*if (screen() instanceof AbstractContainerScreen<?> container) container.lastClickTime = 0;*/
	}

	// The player.

	static void pick() {
		//? if >=26.2 {
		minecraft().pick(1.0F);
		//?} else
		/*minecraft().gameRenderer.pick(1.0F);*/
	}

	static double blockReach(LocalPlayer player) {
		//? if >=1.20.5 {
		return player.blockInteractionRange();
		//?} else
		/*return minecraft().gameMode.getPickRange();*/
	}

	static boolean canReach(LocalPlayer player, Entity entity) {
		//? if >=1.21.11 {
		return player.isWithinEntityInteractionRange(entity, 0);
		//?} else if >=1.20.5 {
		/*return player.canInteractWithEntity(entity, 0);
		*///?} else {
		/*double reach = player.isCreative() ? 6 : 3;
		return entity.getBoundingBox().distanceToSqr(player.getEyePosition()) < reach * reach;
		*///?}
	}

	static boolean infiniteMaterials(LocalPlayer player) {
		//? if >=1.20.5 {
		return player.hasInfiniteMaterials();
		//?} else
		/*return player.isCreative();*/
	}

	static GameType gameMode() {
		return minecraft().gameMode == null ? null : minecraft().gameMode.getPlayerMode();
	}

	// Frames.

	static RenderTarget mainTarget() {
		//? if >=26.2 {
		return minecraft().gameRenderer.mainRenderTarget();
		//?} else
		/*return minecraft().getMainRenderTarget();*/
	}

	/** Reads the target back. The image may arrive some frames later, on the render thread. */
	static void capture(RenderTarget target, Consumer<NativeImage> done) {
		//? if >=1.21.11 {
		Screenshot.takeScreenshot(target, done);
		//?} else
		/*done.accept(Screenshot.takeScreenshot(target));*/
	}

	/** Paints over everything drawn so far, in black or white. */
	static void fill(RenderTarget target, boolean white) {
		//? if >=26.1 {
		float value = white ? 1 : 0;
		com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder().clearColorTexture(target.getColorTexture(), new org.joml.Vector4f(value, value, value, 1));
		//?} else if >=1.21.11 {
		/*com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder().clearColorTexture(target.getColorTexture(), white ? -1 : 0xFF000000);
		*///?} else {
		/*float value = white ? 1 : 0;
		target.bindWrite(true);
		com.mojang.blaze3d.systems.RenderSystem.clearColor(value, value, value, 1);
		com.mojang.blaze3d.systems.RenderSystem.clear(16384, Minecraft.ON_OSX);
		com.mojang.blaze3d.systems.RenderSystem.clearColor(0, 0, 0, 0);
		*///?}
	}

	static boolean terrainDrawn() {
		//? if >=1.21 {
		return minecraft().levelRenderer.hasRenderedAllSections();
		//?} else
		/*return minecraft().levelRenderer.hasRenderedAllChunks();*/
	}

	/** What the game does with every frame besides drawing. */
	static void withoutFrame() {
		Minecraft minecraft = minecraft();
		//? if >=26.4 {
		minecraft.gui.update(minecraft.deltaTracker);
		//?} else if >=26.1 {
		/*minecraft.gui.update();
		*///?}
		//? if >=26.1 {
		minecraft.deltaTracker.advanceRealTime(net.minecraft.util.Util.getMillis());
		minecraft.level.update();
		minecraft.gameRenderer.update(minecraft.deltaTracker);
		com.mojang.blaze3d.systems.RenderSystem.executePendingTasks();
		//?} else {
		/*minecraft.level.pollLightUpdates();
		minecraft.level.getChunkSource().getLightEngine().runLightUpdates();
		var view = minecraft.options.getCameraType();
		Entity entity = minecraft.getCameraEntity() == null ? minecraft.player : minecraft.getCameraEntity();
		minecraft.gameRenderer.getMainCamera().setup(minecraft.level, entity, !view.isFirstPerson(), view.isMirrored(), partialTick(entity));
		*///?}
	}

	//? if >=1.21.11 && <26.1 {
	/*private static float partialTick(Entity entity) {
		return minecraft().level.tickRateManager().isEntityFrozen(entity) ? 1 : minecraft().deltaTracker.getGameTimeDeltaPartialTick(true);
	}
	*///?} else if >=1.20.5 && <1.21.11 {
	/*private static float partialTick(Entity entity) {
		return minecraft().level.tickRateManager().isEntityFrozen(entity) ? 1 : minecraft().timer.getGameTimeDeltaPartialTick(true);
	}
	*///?} else if <1.20.5 {
	/*private static float partialTick(Entity entity) {
		return minecraft().getFrameTime();
	}
	*///?}

	/** Ends the fading in of what is in view. It would be over had the frames that were left out been drawn. */
	static void endFades() {
		//? if >=26.1 {
		for (var section : minecraft().levelRenderer.visibleSections()) if (section.uploadedTime != 0) section.uploadedTime = 1;
		//?} else if >=1.21.11 {
		/*for (var section : minecraft().levelRenderer.visibleSections) if (section.uploadedTime != 0) section.uploadedTime = 1;
		*///?}
	}

	/**
	 * Whether the terrain in view is complete and as it was at the last look. Sections are kept in `known` with what is
	 * drawn for them. One that comes into view because the view moved is no change.
	 */
	static boolean terrainRests(Map<Object, Object> known, boolean moved) {
		if (!terrainDrawn()) return false;
		boolean same = true;
		//? if >=26.4 {
		long now = net.minecraft.util.Util.getMillis(), fade = Math.round(minecraft().options.chunkSectionFadeInTime().get() * 1000);
		// After a teleport the build queue can be empty before the first mesh arrives.
		// The client can already draw a block outline against an otherwise empty sky.
		var client = minecraft();
		if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
			&& !client.levelRenderer.isSectionCompiledAndVisible(hit.getBlockPos(), fade)) return false;
		for (var section : minecraft().levelRenderer.visibleSections()) {
			if (section.getVisibility(now, fade) < 1) return false;
			same &= isKnown(known, section, section.getSectionMesh(), moved);
		}
		//?} else if >=26.1 {
		/*long now = net.minecraft.util.Util.getMillis();
		for (var section : minecraft().levelRenderer.visibleSections()) {
			if (section.getVisibility(now) < 1) return false;
			same &= isKnown(known, section, section.getSectionMesh(), moved);
		}
		*///?} else if >=1.21.11 {
		/*long now = net.minecraft.util.Util.getMillis();
		for (var section : minecraft().levelRenderer.visibleSections) {
			if (section.getVisibility(now) < 1) return false;
			same &= isKnown(known, section, section.getSectionMesh(), moved);
		}
		*///?} else if >=1.20.5 {
		/*for (var section : minecraft().levelRenderer.visibleSections) same &= isKnown(known, section, section.getCompiled(), moved);
		*///?} else
		/*for (var visible : minecraft().levelRenderer.renderChunksInFrustum) same &= isKnown(known, visible.chunk, visible.chunk.getCompiledChunk(), moved);*/
		return same;
	}

	private static boolean isKnown(Map<Object, Object> known, Object section, Object drawn, boolean moved) {
		Object before = known.put(section, drawn);
		return before == drawn || before == null && moved;
	}

	/** The game draws less often once nobody touched it for a minute. */
	static void active() {
		//? if >=1.21.11 {
		minecraft().getFramerateLimitTracker().onInputReceived();
		//?}
	}

	static int framerateLimit() {
		//? if >=1.21.11 {
		return minecraft().getFramerateLimitTracker().getFramerateLimit();
		//?} else
		/*return minecraft().options.framerateLimit().get();*/
	}

	static Vec3 cameraPosition() {
		//? if >=26.1 {
		return minecraft().gameRenderer.mainCamera().position();
		//?} else if >=1.21.11 {
		/*return minecraft().gameRenderer.getMainCamera().position();
		*///?} else
		/*return minecraft().gameRenderer.getMainCamera().getPosition();*/
	}

	static Vec3 cameraForward() {
		//? if >=26.1 {
		return forward(minecraft().gameRenderer.mainCamera());
		//?} else
		/*return forward(minecraft().gameRenderer.getMainCamera());*/
	}

	static Vec3 forward(Camera camera) {
		//? if >=1.21.11 {
		return new Vec3(camera.forwardVector());
		//?} else
		/*return new Vec3(camera.getLookVector());*/
	}

	// Debug overlays. Their state is opaque, to be put back later.

	static Object debugOverlay(boolean hitboxes) {
		//? if >=1.21.11 {
		return minecraft().debugEntries.getStatus(hitboxes ? DebugScreenEntries.ENTITY_HITBOXES : DebugScreenEntries.CHUNK_BORDERS);
		//?} else
		/*return hitboxes ? minecraft().getEntityRenderDispatcher().shouldRenderHitBoxes() : minecraft().debugRenderer.renderChunkborder;*/
	}

	static void debugOverlay(boolean hitboxes, Object state) {
		//? if >=1.21.11 {
		minecraft().debugEntries.setStatus(hitboxes ? DebugScreenEntries.ENTITY_HITBOXES : DebugScreenEntries.CHUNK_BORDERS, (DebugScreenEntryStatus) state);
		//?} else {
		/*if (hitboxes) minecraft().getEntityRenderDispatcher().setRenderHitBoxes((Boolean) state);
		else minecraft().debugRenderer.renderChunkborder = (Boolean) state;
		*///?}
	}

	static Object debugState(boolean on) {
		//? if >=1.21.11 {
		return on ? DebugScreenEntryStatus.ALWAYS_ON : DebugScreenEntryStatus.NEVER;
		//?} else
		/*return on;*/
	}

	/** Hides the HUD, and with it the hand and the outline of the block in reach, as F1 does. Returns whether they were hidden before. */
	static boolean hideHud(boolean hide) {
		//? if >=26.2 {
		boolean before = minecraft().gui.hud.isHidden;
		minecraft().gui.hud.isHidden = hide;
		//?} else {
		/*boolean before = minecraft().options.hideGui;
		minecraft().options.hideGui = hide;
		*///?}
		return before;
	}

	// The world.

	/** Whether the client already has the level but still covers it with a loading screen. */
	static boolean loadsTerrain(Screen screen) {
		//? if <1.21.11 {
		/*if (screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen) return true;
		*///?}
		return screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen;
	}

	/** Goes on where the game asks about experimental settings, which a mod's own dimension counts as. It asks each time such a world is opened. */
	static void answerExperimental(Screen screen) {
		if (!(screen instanceof net.minecraft.client.gui.screens.BackupConfirmScreen question)) return;
		if (!(screen.getTitle().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents title) || !title.getKey().equals("selectWorld.backupQuestion.experimental")) return;
		//? if >=1.20.5 {
		question.onProceed.proceed(false, false);
		//?} else
		/*question.listener.proceed(false, false);*/
	}

	/** Saves and closes the world, and returns when its server has stopped. */
	static void leaveWorld() {
		var saving = net.minecraft.network.chat.Component.translatable("menu.savingLevel");
		//? if >=1.21.11 {
		minecraft().disconnectFromWorld(saving);
		//?} else {
		/*minecraft().level.disconnect();
		//? if >=1.20.5 {
		minecraft().disconnect(new net.minecraft.client.gui.screens.GenericMessageScreen(saving));
		//?} else
		minecraft().clearLevel(new net.minecraft.client.gui.screens.GenericDirtMessageScreen(saving));
		setScreen(new TitleScreen());
		*///?}
	}

	static void deleteWorld() throws java.io.IOException {
		try (var world = minecraft().getLevelSource().createAccess(World.NAME)) {
			world.deleteLevel();
		}
	}

	/** Runs the body once whatever is running now has returned. */
	static void schedule(Runnable body) {
		//? if >=1.21.11 {
		minecraft().schedule(body);
		//?} else
		/*minecraft().tell(body);*/
	}

	/** Whether this is what the game shows when it could not read a world or its data packs. */
	static boolean offersRepair(Screen screen) {
		//? if >=1.20.5 {
		if (screen instanceof net.minecraft.client.gui.screens.RecoverWorldDataScreen) return true;
		//?}
		return screen instanceof net.minecraft.client.gui.screens.DatapackLoadFailureScreen;
	}

	/** If a mod stops the game from creating the world, a directory without this file stays behind. The next try then fills it. */
	private static boolean worldSaved() {
		Path world = minecraft().getLevelSource().getBaseDir().resolve(World.NAME);
		return Files.exists(world.resolve("level.dat")) || Files.exists(world.resolve("level.dat_old"));
	}

	static void openWorld() {
		if (worldSaved()) {
			//? if >=1.20.5 {
			minecraft().createWorldOpenFlows().openWorld(World.NAME, () -> setScreen(new TitleScreen()));
			//?} else
			/*minecraft().createWorldOpenFlows().loadLevel(new TitleScreen(), World.NAME);*/
			return;
		}
		Terrain terrain = Terrain.ofRun();
		WorldOptions options = WorldOptions.defaultWithRandomSeed().withSeed(OptionalLong.of(terrain.seed())).withStructures(terrain.normal());
		//? if >=26.1 {
		LevelSettings settings = new LevelSettings(World.NAME, GameType.SURVIVAL,
				new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false), true, WorldDataConfiguration.DEFAULT);
		//?} else if >=1.21.11 {
		/*LevelSettings settings = new LevelSettings(World.NAME, GameType.SURVIVAL, false, Difficulty.NORMAL, true,
				new net.minecraft.world.level.gamerules.GameRules(WorldDataConfiguration.DEFAULT.enabledFeatures()), WorldDataConfiguration.DEFAULT);
		*///?} else {
		/*LevelSettings settings = new LevelSettings(World.NAME, GameType.SURVIVAL, false, Difficulty.NORMAL, true,
				new net.minecraft.world.level.GameRules(), WorldDataConfiguration.DEFAULT);
		*///?}
		//? if >=1.20.5 {
		minecraft().createWorldOpenFlows().createFreshLevel(World.NAME, settings, options, ClientBridge::flat, new TitleScreen());
		//?} else
		/*minecraft().createWorldOpenFlows().createFreshLevel(World.NAME, settings, options, ClientBridge::flat);*/
	}

	/** The client's next tick starts one tick after this moment on the game's clock. */
	static void startTick(long millis) {
		//? if >=1.21.11 {
		var timer = minecraft().deltaTracker;
		//?} else
		/*var timer = minecraft().timer;*/
		//? if >=1.20.5 {
		timer.deltaTickResidual = 0;
		//?} else
		/*timer.partialTick = 0;*/
		timer.lastMs = millis;
	}

	/** Block light flickers around the value it has. */
	static void steadyLight() {
		//? if >=26.1 {
		minecraft().gameRenderer.lightmapRenderStateExtractor.blockLightFlicker = 0;
		//?} else
		/*minecraft().gameRenderer.lightTexture().blockLightRedFlicker = 0;*/
	}

	/** Generators that outlive what uses them, besides those of the level and its entities. */
	static List<RandomSource> sharedRandoms() {
		Minecraft minecraft = minecraft();
		return List.of(minecraft.particleEngine.random, minecraft.getConnection().random, SpellParticle.RANDOM,
				//? if >=1.20.5 {
				net.minecraft.world.level.block.entity.EnchantingTableBlockEntity.RANDOM,
				//?} else
				/*net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity.RANDOM,*/
				//? if >=26.1 {
				minecraft.gameRenderer.lightmapRenderStateExtractor.randomSource);
				//?} else if >=1.21.11 {
				/*minecraft.gameRenderer.lightTexture().randomSource);
				*///?} else
				/*net.minecraft.client.particle.GlowParticle.RANDOM);*/
	}
}
