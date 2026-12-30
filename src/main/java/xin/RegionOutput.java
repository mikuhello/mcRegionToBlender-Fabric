package xin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

final class RegionOutput implements AutoCloseable {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final long PART_BYTES = 384L * 1024 * 1024;
    private final Path directory;
    private final Path pendingStates;
    private final BufferedWriter states;
    private GlbWriter glb;
    private int parts;

    RegionOutput(Path directory, String dimension, RegionBounds bounds) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
        pendingStates = Files.createTempFile(directory, "blocks-", ".jsonl.gz.part");
        states = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(pendingStates), 32768), StandardCharsets.UTF_8));
        try {
            line(Map.of("format", 1, "minecraft", "26.4.1", "dimension", dimension,
                    "center", List.of(bounds.x(), bounds.y(), bounds.z()), "radiusChunks", bounds.chunks().toString(),
                    "defaultBlock", "minecraft:air"));
            glb = new GlbWriter(directory);
        } catch (IOException | RuntimeException failure) {
            try {
                close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    void section(int x, int y, int z, Map<BlockState, Integer> palette, IntArrayList blocks, RegionMesh mesh) throws IOException {
        if (!blocks.isEmpty()) {
            var entries = palette.keySet().stream().map(state -> {
                String description = state.toString();
                int properties = description.indexOf('[');
                return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()
                        + (properties < 0 ? "" : description.substring(properties));
            }).toList();
            line(Map.of("section", List.of(x, y, z), "palette", entries, "blocks", blocks.toIntArray()));
        }
        if (glb.size() > 0 && glb.size() + mesh.byteSize() > PART_BYTES) {
            finishMesh();
            glb = new GlbWriter(directory);
        }
        glb.section("Chunk " + x + " " + z + " section " + y, mesh);
    }

    void finish() throws IOException {
        finishMesh();
        states.close();
        Files.move(pendingStates, directory.resolve("blocks.jsonl.gz"), StandardCopyOption.REPLACE_EXISTING);
    }

    private void finishMesh() throws IOException {
        String name = parts++ == 0 ? "region.glb" : "region-" + parts + ".glb";
        glb.finish(directory.resolve(name));
        glb.close();
        glb = null;
    }

    private void line(Object record) throws IOException {
        states.write(JSON.toJson(record));
        states.newLine();
    }

    @Override
    public void close() throws IOException {
        try {
            if (glb != null) {
                glb.close();
            }
        } finally {
            try {
                states.close();
            } finally {
                Files.deleteIfExists(pendingStates);
            }
        }
    }
}
