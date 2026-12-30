package xin;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

final class RegionCapture {
    static final class Section {
        final int x;
        final int y;
        final int z;
        final Map<BlockState, Integer> palette = new LinkedHashMap<>();
        final IntArrayList blocks = new IntArrayList();
        final RegionMesh mesh = new RegionMesh();
        final LevelChunkSection source;
        int position;

        Section(int x, int y, int z, LevelChunkSection source) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.source = source;
        }
    }

    final ClientLevel level;
    final RegionBounds bounds;
    private final double radiusSquared;
    private final List<ChunkPos> candidates;
    private final LongOpenHashSet selected;
    private final RegionModels models;
    private final BlockAndTintGetter scene = new ExportView();
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
    private int nextChunk;
    private int nextSection;
    private LevelChunk chunk;
    private Section working;
    long blocks;
    long skipped;
    long renderErrors;
    long unsupportedModels;

    RegionCapture(Minecraft client, ClientLevel level, RegionBounds bounds, List<ChunkPos> candidates) {
        this.level = level;
        this.bounds = bounds;
        radiusSquared = bounds.radiusSquared();
        this.candidates = candidates;
        selected = new LongOpenHashSet(candidates.size());
        for (ChunkPos chunk : candidates) {
            selected.add(chunk.pack());
        }
        models = new RegionModels(client);
    }

    Section step(long deadline) {
        do {
            if (working == null) {
                if (chunk == null) {
                    if (nextChunk == candidates.size()) {
                        return null;
                    }
                    ChunkPos candidate = candidates.get(nextChunk++);
                    try {
                        chunk = level.getChunkSource().getChunk(candidate.x(), candidate.z(), ChunkStatus.FULL, false);
                    } catch (RuntimeException failure) {
                        reportSkipped(failure);
                        continue;
                    }
                    if (chunk == null) {
                        skipped++;
                        continue;
                    }
                    nextSection = 0;
                }
                if (nextSection == chunk.getSectionsCount()) {
                    chunk = null;
                    continue;
                }
                int index = nextSection++;
                try {
                    working = openSection(index);
                } catch (RuntimeException failure) {
                    reportSkipped(failure);
                }
                continue;
            }

            Section section = working;
            try {
                int end = Math.min(4096, section.position + 64);
                while (section.position < end) {
                    render(section, section.position++);
                }
                if (section.position == 4096) {
                    working = null;
                    blocks += section.blocks.size() / 2;
                    return section;
                }
            } catch (RuntimeException failure) {
                reportSkipped(failure);
                working = null;
            }
        } while (System.nanoTime() < deadline);
        return null;
    }

    private Section openSection(int index) {
        int sectionY = chunk.getSectionYFromSectionIndex(index);
        int y = sectionY * 16;
        ChunkPos pos = chunk.getPos();
        int x = pos.x() * 16;
        int z = pos.z() * 16;
        if (!bounds.intersects(x, y, z, x + 15, y + 15, z + 15)) {
            return null;
        }
        LevelChunkSection source = chunk.getSection(index);
        return source.hasOnlyAir() ? null : new Section(pos.x(), sectionY, pos.z(), source.copy());
    }

    private void render(Section section, int index) {
        int x = index & 15;
        int y = index >> 8;
        int z = (index >> 4) & 15;
        position.set(section.x * 16 + x, section.y * 16 + y, section.z * 16 + z);
        if (!bounds.contains(position.getX(), position.getY(), position.getZ(), radiusSquared)) {
            return;
        }
        BlockState state = section.source.getBlockState(x, y, z);
        if (state.isAir()) {
            return;
        }
        Integer paletteIndex = section.palette.get(state);
        if (paletteIndex == null) {
            paletteIndex = section.palette.size();
            section.palette.put(state, paletteIndex);
        }
        section.blocks.add(index);
        section.blocks.add(paletteIndex);
        try {
            if (!models.render(section.mesh, scene, position, state, bounds)) {
                unsupportedModels++;
            }
        } catch (RuntimeException failure) {
            if (renderErrors++ < 3) {
                RegionClient.LOGGER.warn("Could not export geometry for {} at {}", state, position, failure);
            }
        }
    }

    private void reportSkipped(RuntimeException failure) {
        if (skipped++ < 3) {
            RegionClient.LOGGER.warn("Treating an unreadable region section as air", failure);
        }
    }

    int scanned() {
        return chunk == null ? nextChunk : nextChunk - 1;
    }

    int total() {
        return candidates.size();
    }

    boolean done() {
        return chunk == null && working == null && nextChunk == candidates.size();
    }

    void skipRemaining() {
        skipped += candidates.size() - scanned();
        working = null;
        chunk = null;
        nextChunk = candidates.size();
    }

    private final class ExportView implements BlockAndTintGetter {
        private final BlockState air = Blocks.AIR.defaultBlockState();

        private boolean inRegion(BlockPos pos) {
            return bounds.contains(pos.getX(), pos.getY(), pos.getZ(), radiusSquared)
                    && selected.contains(ChunkPos.pack(pos));
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if (working != null && (pos.getX() >> 4) == working.x
                    && (pos.getY() >> 4) == working.y && (pos.getZ() >> 4) == working.z) {
                return inRegion(pos) ? working.source.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15) : air;
            }
            return inRegion(pos) ? level.getBlockState(pos) : air;
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return inRegion(pos) ? level.getBlockEntity(pos) : null;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return level.getLightEngine();
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return level.cardinalLighting();
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            return level.getBlockTint(pos, resolver);
        }

        @Override
        public int getHeight() {
            return level.getHeight();
        }

        @Override
        public int getMinY() {
            return level.getMinY();
        }
    }
}
