package xin;

import com.google.gson.Gson;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

final class GlbWriter implements Closeable {
    private static final int FLOAT = 5126;
    private static final int UNSIGNED_INT = 5125;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};

    private final Path spool;
    private final DataOutputStream binary;
    private final List<Object> views = new ArrayList<>();
    private final List<Object> accessors = new ArrayList<>();
    private final List<Object> nodes = new ArrayList<>();
    private final List<Object> meshes = new ArrayList<>();
    private final List<Object> images = new ArrayList<>();
    private final List<Object> textures = new ArrayList<>();
    private final List<Object> materials = new ArrayList<>();
    private final Map<RegionMesh.Texture, Integer> textureIds = new HashMap<>();
    private final Map<RegionMesh.Material, Integer> materialIds = new HashMap<>();
    private int offset;

    GlbWriter(Path directory) throws IOException {
        spool = Files.createTempFile(directory, "mesh-", ".bin");
        binary = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(spool), 128 * 1024));
    }

    long size() {
        return offset;
    }

    void section(String name, RegionMesh section) throws IOException {
        List<Object> primitives = new ArrayList<>();
        for (var group : section.vertices.entrySet()) {
            primitives.add(primitive(group.getKey(), group.getValue()));
        }
        if (!primitives.isEmpty()) {
            int meshIndex = append(meshes, Map.of("name", name, "primitives", primitives));
            nodes.add(Map.of("name", name, "mesh", meshIndex));
        }
    }

    private Map<String, Object> primitive(RegionMesh.Material material, FloatArrayList data) throws IOException {
        int count = data.size() / RegionMesh.STRIDE;
        int start = offset;
        float[] min = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
        float[] max = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
        for (int i = 0; i < data.size(); i++) {
            float value = data.getFloat(i);
            int component = i % RegionMesh.STRIDE;
            if (component < 3) {
                min[component] = Math.min(min[component], value);
                max[component] = Math.max(max[component], value);
            }
            int32(binary, Float.floatToRawIntBits(value));
        }
        offset += data.size() * Float.BYTES;
        int vertexView = append(views, Map.of("buffer", 0, "byteOffset", start, "byteLength", offset - start,
                "byteStride", RegionMesh.STRIDE * Float.BYTES, "target", 34962));
        int position = append(accessors, Map.of("bufferView", vertexView, "componentType", FLOAT,
                "count", count, "type", "VEC3", "min", min, "max", max));
        int normal = attribute(vertexView, 12, count, "VEC3");
        int uv = attribute(vertexView, 24, count, "VEC2");
        int color = attribute(vertexView, 32, count, "VEC4");

        start = offset;
        for (int base = 0; base < count; base += 4) {
            for (int index : TRIANGLES) {
                int32(binary, base + index);
            }
        }
        int indexCount = count / 4 * TRIANGLES.length;
        offset += indexCount * Integer.BYTES;
        int indexView = append(views, Map.of("buffer", 0, "byteOffset", start, "byteLength", offset - start, "target", 34963));
        int indices = append(accessors, Map.of("bufferView", indexView, "componentType", UNSIGNED_INT, "count", indexCount, "type", "SCALAR"));
        return Map.of("attributes", Map.of("POSITION", position, "NORMAL", normal, "TEXCOORD_0", uv, "COLOR_0", color),
                "indices", indices, "material", materialId(material));
    }

    private int attribute(int view, int byteOffset, int count, String type) {
        return append(accessors, Map.of("bufferView", view, "byteOffset", byteOffset, "componentType", FLOAT, "count", count, "type", type));
    }

    private int materialId(RegionMesh.Material material) throws IOException {
        Integer existing = materialIds.get(material);
        if (existing != null) {
            return existing;
        }
        RegionMesh.Texture texture = material.texture();
        Integer textureId = textureIds.get(texture);
        if (textureId == null) {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (!ImageIO.write(texture.image(), "png", png)) {
                throw new IOException("No PNG writer");
            }
            int view = append(views, Map.of("buffer", 0, "byteOffset", offset, "byteLength", png.size()));
            png.writeTo(binary);
            offset += png.size();
            while (offset % 4 != 0) {
                binary.write(0);
                offset++;
            }
            int image = append(images, Map.of("name", texture.name(), "bufferView", view, "mimeType", "image/png"));
            textureId = append(textures, Map.of("sampler", 0, "source", image));
            textureIds.put(texture, textureId);
        }

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", texture.name() + " " + material.surface().name().toLowerCase(java.util.Locale.ROOT));
        json.put("alphaMode", material.surface().name());
        json.put("pbrMetallicRoughness", Map.of("baseColorTexture", Map.of("index", textureId), "metallicFactor", 0, "roughnessFactor", 1));
        if (material.emissive()) {
            json.put("emissiveTexture", Map.of("index", textureId));
            json.put("emissiveFactor", List.of(1, 1, 1));
        }
        int id = append(materials, json);
        materialIds.put(material, id);
        return id;
    }

    void finish(Path target) throws IOException {
        binary.close();
        List<Integer> sceneNodes = new ArrayList<>();
        for (int node = 0; node < nodes.size(); node++) {
            sceneNodes.add(node);
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("asset", Map.of("version", "2.0", "generator", "MC Region to Blender"));
        json.put("scene", 0);
        json.put("scenes", List.of(sceneNodes.isEmpty() ? Map.of("name", "Region") : Map.of("name", "Region", "nodes", sceneNodes)));
        if (!nodes.isEmpty()) {
            json.put("nodes", nodes);
            json.put("meshes", meshes);
            json.put("accessors", accessors);
            json.put("bufferViews", views);
            json.put("buffers", List.of(Map.of("byteLength", offset)));
            json.put("materials", materials);
            json.put("images", images);
            json.put("textures", textures);
            json.put("samplers", List.of(Map.of("magFilter", 9728, "minFilter", 9728, "wrapS", 33071, "wrapT", 33071)));
        }
        byte[] header = new Gson().toJson(json).getBytes(StandardCharsets.UTF_8);
        int padded = (header.length + 3) & ~3;
        Path pending = Files.createTempFile(target.getParent(), "region-", ".glb.part");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(pending)))) {
                int32(out, 0x46546C67);
                int32(out, 2);
                int32(out, 20 + padded + (offset > 0 ? 8 + offset : 0));
                int32(out, padded);
                int32(out, 0x4E4F534A);
                out.write(header);
                for (int i = header.length; i < padded; i++) {
                    out.writeByte(32);
                }
                if (offset > 0) {
                    int32(out, offset);
                    int32(out, 0x004E4942);
                    Files.copy(spool, out);
                }
            }
            Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            binary.close();
        } finally {
            Files.deleteIfExists(spool);
        }
    }

    private static int append(List<Object> list, Object entry) {
        int index = list.size();
        list.add(entry);
        return index;
    }

    private static void int32(DataOutputStream out, int value) throws IOException {
        out.writeInt(Integer.reverseBytes(value));
    }
}
