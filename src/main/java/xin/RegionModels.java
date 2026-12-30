package xin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import java.awt.image.BufferedImage;
import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderingRegistry;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.renderer.v1.render.AltModelBlockRenderer;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import xin.mixin.SpriteContentsAccessor;

final class RegionModels {
    private final ModelManager models;
    private final BlockEntityRenderDispatcher entities;
    private final AltModelBlockRenderer blocks;
    private final FluidRenderer fluids;
    private final SpriteFinder sprites;
    private final QuadEmitter emitter;
    private final Map<SpriteContents, RegionMesh.Texture> textures = new IdentityHashMap<>();
    private final float[] pos = new float[12];
    private final float[] uv = new float[8];
    private final int[] colors = new int[4];
    private RegionMesh mesh;

    RegionModels(Minecraft client) {
        models = client.getModelManager();
        entities = client.getBlockEntityRenderDispatcher();
        Renderer renderer = Renderer.get();
        blocks = renderer.altModelBlockRenderer(false, true, client.getBlockColors());
        emitter = renderer.quadEmitter(this::blockQuad);
        fluids = new FluidRenderer(models.getFluidStateModelSet());
        sprites = client.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).spriteFinder();
    }

    boolean render(RegionMesh mesh, BlockAndTintGetter world, BlockPos posBlock, BlockState state, RegionBounds bounds) {
        this.mesh = mesh;
        float x = (float) (posBlock.getX() - bounds.x());
        float y = (float) (posBlock.getY() - bounds.y());
        float z = (float) (posBlock.getZ() - bounds.z());
        boolean baked = state.getRenderShape() == RenderShape.MODEL;
        if (baked) {
            BlockStateModel model = models.getBlockStateModelSet().get(state);
            blocks.tesselateBlock(emitter, x, y, z, world, posBlock, state, model, state.getSeed(posBlock));
        }
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            FluidRenderer.Output output = (layer, fx, fy, fz, quad, tint, brightness, light) -> {
                for (int i = 0; i < 4; i++) {
                    var vertex = quad.position(i);
                    pos[i * 3] = x - (posBlock.getX() & 15) + fx + vertex.x();
                    pos[i * 3 + 1] = y - (posBlock.getY() & 15) + fy + vertex.y();
                    pos[i * 3 + 2] = z - (posBlock.getZ() & 15) + fz + vertex.z();
                    uv[i * 2] = net.minecraft.client.model.geom.builders.UVPair.unpackU(quad.packedUV(i));
                    uv[i * 2 + 1] = net.minecraft.client.model.geom.builders.UVPair.unpackV(quad.packedUV(i));
                    colors[i] = tint;
                }
                float u = (uv[0] + uv[2] + uv[4] + uv[6]) / 4;
                float v = (uv[1] + uv[3] + uv[5] + uv[7]) / 4;
                TextureAtlasSprite sprite = sprites.find(u, v);
                mesh.quad(material(sprite, layer, false), pos, localUv(sprite, uv), colors);
            };
            var handler = FluidRenderingRegistry.get(fluid.getType());
            if (handler == null) {
                fluids.tesselate(world, posBlock, output, state, fluid);
            } else {
                handler.renderFluid(fluids, posBlock, world, output, state, fluid);
            }
        }
        if (!state.hasBlockEntity()) {
            return true;
        }
        BlockEntity entity = world.getBlockEntity(posBlock);
        if (entity == null) {
            return baked;
        }
        BlockEntityRenderer<BlockEntity, BlockEntityRenderState> renderer = entities.getRenderer(entity);
        return renderer == null ? baked : blockEntity(renderer, entity, x, y, z, bounds, baked);
    }

    private boolean blockEntity(BlockEntityRenderer<BlockEntity, BlockEntityRenderState> renderer, BlockEntity entity,
                                float x, float y, float z, RegionBounds bounds, boolean baked) {
        Vec3 cameraPosition = new Vec3(bounds.x(), bounds.y(), bounds.z());
        BlockEntityRenderState state = renderer.createRenderState();
        renderer.extractRenderState(entity, state, 1, cameraPosition, null);
        CameraRenderState camera = new CameraRenderState();
        camera.pos = cameraPosition;
        camera.blockPos = BlockPos.containing(cameraPosition);
        PoseStack pose = new PoseStack();
        pose.translate(x, y, z);
        SubmitNodeStorage submits = new SubmitNodeStorage();
        renderer.submit(state, pose, submits, camera);
        int[] captured = {0};
        boolean[] omitted = {false};
        submits.drainPhases(phase -> phase.sortInto((submit, ordered) -> {
            if (submit instanceof ModelFeatureRenderer.Submit<?> model && model.uvMapping() instanceof TextureAtlasSprite sprite) {
                captureModel(model, sprite);
                captured[0]++;
            } else {
                omitted[0] = true;
            }
        }));
        return !omitted[0] && (baked || captured[0] > 0);
    }

    private <S> void captureModel(ModelFeatureRenderer.Submit<S> submit, TextureAtlasSprite sprite) {
        ChunkSectionLayer layer = submit.renderType().hasBlending() ? ChunkSectionLayer.TRANSLUCENT
                : ChunkSectionLayer.byTransparency(sprite.transparency());
        RegionMesh.Material material = material(sprite, layer, false);
        QuadStream collector = new QuadStream((positions, uv, tint) -> mesh.quad(material, positions, uv, tint));
        PoseStack pose = new PoseStack();
        pose.last().set(submit.pose());
        submit.model().setupAnim(submit.state());
        submit.model().renderToBuffer(pose, collector, submit.lightCoords(), submit.overlayCoords(), submit.tintedColor());
        collector.endVertex();
    }

    private void blockQuad(QuadView quad) {
        TextureAtlasSprite sprite = sprites.find(quad);
        for (int i = 0; i < 4; i++) {
            pos[i * 3] = quad.x(i);
            pos[i * 3 + 1] = quad.y(i);
            pos[i * 3 + 2] = quad.z(i);
            uv[i * 2] = quad.u(i);
            uv[i * 2 + 1] = quad.v(i);
            colors[i] = quad.color(i);
        }
        mesh.quad(material(sprite, quad.chunkLayer(), quad.emissive()), pos, localUv(sprite, uv), colors);
    }

    private RegionMesh.Material material(TextureAtlasSprite sprite, ChunkSectionLayer layer, boolean emissive) {
        RegionMesh.Surface surface = layer == ChunkSectionLayer.TRANSLUCENT ? RegionMesh.Surface.BLEND
                : layer == ChunkSectionLayer.CUTOUT ? RegionMesh.Surface.MASK : RegionMesh.Surface.OPAQUE;
        return new RegionMesh.Material(textures.computeIfAbsent(sprite.contents(), RegionModels::copySprite), surface, emissive);
    }

    private static RegionMesh.Texture copySprite(SpriteContents sprite) {
        NativeImage image = ((SpriteContentsAccessor) sprite).region$originalImage();
        int width = sprite.width();
        int height = sprite.height();
        int columns = image.getWidth() / width;
        int frame = sprite.isAnimated() ? sprite.getUniqueFrames().getFirst() : 0;
        int startX = frame % columns * width;
        int startY = frame / columns * height;
        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                copy.setRGB(x, y, image.getPixel(startX + x, startY + y));
            }
        }
        return new RegionMesh.Texture(sprite.name().toString(), copy);
    }

    private static float[] localUv(TextureAtlasSprite sprite, float[] uv) {
        float width = sprite.getU1() - sprite.getU0();
        float height = sprite.getV1() - sprite.getV0();
        for (int i = 0; i < 8; i += 2) {
            uv[i] = (uv[i] - sprite.getU0()) / width;
            uv[i + 1] = (uv[i + 1] - sprite.getV0()) / height;
        }
        return uv;
    }

}
