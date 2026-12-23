package heliograph.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import heliograph.ChamberBlockEntity;
import heliograph.ChamberPart;
import heliograph.EmitterBlockEntity;
import heliograph.Heliograph;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** Draws the beam in front of a heliostat or chamber, and the crystal inside a finished chamber. */
final class EmitterRenderer<T extends EmitterBlockEntity> implements BlockEntityRenderer<T, EmitterRenderer.State> {
	private static final Identifier CRYSTAL = Heliograph.id("textures/entity/crystal.png");
	/** From the middle of the block to where its beam starts: a heliostat's mirror, or a chamber's lens. */
	private static final float MIRROR = 0.12F, LENS = 0.2F;

	static final class State extends BlockEntityRenderState {
		Direction facing = Direction.NORTH;
		boolean shining, crystal;
		int open, beamColor, crystalColor;
		float start, end, time, fill, width;
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(T entity, State state, float partialTicks, Vec3 camera, ModelFeatureRenderer.@Nullable CrumblingOverlay breaking) {
		BlockEntityRenderer.super.extractRenderState(entity, state, partialTicks, camera, breaking);
		state.facing = entity.facing();
		state.shining = entity.shining();
		state.open = entity.beam();
		state.beamColor = entity.light().color;
		state.time = entity.getLevel() == null ? 0 : Math.floorMod(entity.getLevel().getGameTime(), 1440) + partialTicks;
		state.width = EmitterBlockEntity.beamWidth;
		state.start = MIRROR;
		// A chamber's panes sit in the middle of its blocks.
		boolean chamberAhead = entity.shining() && entity.getLevel() != null
				&& entity.getLevel().getBlockState(entity.getBlockPos().relative(entity.facing(), entity.beam() + 1)).getBlock() instanceof ChamberPart;
		state.end = 0.5F + entity.beam() + (chamberAhead ? 0.5F : 0);
		state.crystal = false;
		if (entity instanceof ChamberBlockEntity chamber) {
			state.start = LENS;
			state.crystal = chamber.formed();
			state.crystalColor = chamber.lens().color;
			state.fill = (float) chamber.stored() / ChamberBlockEntity.CAPACITY;
		}
	}

	@Override
	public void submit(State state, PoseStack pose, SubmitNodeCollector nodes, CameraRenderState camera) {
		if (state.shining) beam(state, pose, nodes);
		if (state.crystal) crystal(state, pose, nodes);
	}

	private static void beam(State state, PoseStack pose, SubmitNodeCollector nodes) {
		float length = state.end - state.start;
		// The beacon's beam goes up from the bottom of a block, so turn up into forward.
		int blocks = Math.max(1, state.open);
		pose.pushPose();
		pose.translate(0.5F, 0.5F, 0.5F);
		pose.rotate(state.facing.getRotation());
		pose.translate(-0.5F, state.start, -0.5F);
		pose.scale(1, length / blocks, 1);
		BeaconRenderer.submitBeaconBeam(pose, nodes, BeaconRenderer.BEAM_LOCATION, 1, state.time % 40, 0, blocks, state.beamColor, 0.07F * state.width, 0.17F * state.width);
		pose.popPose();
	}

	/** Everything drawn here repeats every 80 ticks, so a recording of that many loops. */
	private static void crystal(State state, PoseStack pose, SubmitNodeCollector nodes) {
		Vec3 back = state.facing.getOpposite().getUnitVec3();
		float size = 0.34F + 0.28F * state.fill;
		pose.pushPose();
		pose.translate(0.5 + back.x, 0.5 + 0.06 * Mth.sin(state.time * Mth.TWO_PI / 80), 0.5 + back.z);
		pose.rotateDegrees(Axis.YP, state.time * 2.25F);
		pose.scale(size, size * 1.35F, size);
		int solid = ARGB.srgbLerp(0.22F, state.crystalColor, 0xFFFFFFFF), halo = ARGB.color(90 + (int) (90 * state.fill), state.crystalColor);
		nodes.submitCustomGeometry(pose, RenderTypes.entitySolid(CRYSTAL), (at, buffer) -> octahedron(at, buffer, solid));
		pose.scale(1.2F, 1.2F, 1.2F);
		nodes.submitCustomGeometry(pose, RenderTypes.entityTranslucentEmissive(CRYSTAL), (at, buffer) -> octahedron(at, buffer, halo));
		pose.popPose();
	}

	private static void octahedron(PoseStack.Pose pose, VertexConsumer buffer, int color) {
		for (int side = 0; side < 4; side++) {
			float a = side * Mth.HALF_PI, b = a + Mth.HALF_PI;
			Vector3f left = new Vector3f(Mth.cos(a), 0, Mth.sin(a)), right = new Vector3f(Mth.cos(b), 0, Mth.sin(b));
			face(pose, buffer, color, new Vector3f(0, 1, 0), right, left);
			face(pose, buffer, color, new Vector3f(0, -1, 0), left, right);
		}
	}

	/** A triangle, as a quad that uses its tip twice. */
	private static void face(PoseStack.Pose pose, VertexConsumer buffer, int color, Vector3f tip, Vector3f second, Vector3f third) {
		Vector3f normal = new Vector3f(tip).add(second).add(third).normalize();
		vertex(pose, buffer, color, tip, 0.5F, 0, normal);
		vertex(pose, buffer, color, second, 1, 1, normal);
		vertex(pose, buffer, color, third, 0, 1, normal);
		vertex(pose, buffer, color, tip, 0.5F, 0, normal);
	}

	private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, int color, Vector3f at, float u, float v, Vector3f normal) {
		buffer.addVertex(pose, at.x, at.y, at.z).setColor(color).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightCoordsUtil.FULL_BRIGHT).setNormal(pose, normal.x, normal.y, normal.z);
	}

	@Override
	public boolean shouldRenderOffScreen() {
		return true;
	}

	@Override
	public int getViewDistance() {
		return 96;
	}
}
