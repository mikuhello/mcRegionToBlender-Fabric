package xin;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;
import it.unimi.dsi.fastutil.floats.FloatArrayList;

final class RegionMesh {
    static final int STRIDE = 12;
    private static final float[] LINEAR_RGB = new float[256];

    static {
        for (int i = 0; i < LINEAR_RGB.length; i++) {
            double srgb = i / 255.0;
            LINEAR_RGB[i] = (float) (srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4));
        }
    }

    enum Surface { OPAQUE, MASK, BLEND }

    record Texture(String name, BufferedImage image) {}
    record Material(Texture texture, Surface surface, boolean emissive) {}

    final Map<Material, FloatArrayList> vertices = new LinkedHashMap<>();

    void quad(Material material, float[] positions, float[] uv, int[] argb) {
        // The sum of the two triangle normals also works for sloped, nonplanar fluid quads.
        float ax = positions[6] - positions[0];
        float ay = positions[7] - positions[1];
        float az = positions[8] - positions[2];
        float bx = positions[9] - positions[3];
        float by = positions[10] - positions[4];
        float bz = positions[11] - positions[5];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(length > 0) || !Float.isFinite(length)) {
            return;
        }

        FloatArrayList buffer = vertices.computeIfAbsent(material, ignored -> new FloatArrayList());
        for (int vertex = 0; vertex < 4; vertex++) {
            buffer.add(positions[vertex * 3]);
            buffer.add(positions[vertex * 3 + 1]);
            buffer.add(positions[vertex * 3 + 2]);
            buffer.add(nx / length);
            buffer.add(ny / length);
            buffer.add(nz / length);
            buffer.add(uv[vertex * 2]);
            buffer.add(uv[vertex * 2 + 1]);
            int color = argb[vertex];
            buffer.add(LINEAR_RGB[(color >>> 16) & 255]);
            buffer.add(LINEAR_RGB[(color >>> 8) & 255]);
            buffer.add(LINEAR_RGB[color & 255]);
            buffer.add((color >>> 24) / 255.0f);
        }
    }

    long byteSize() {
        long size = 0;
        for (FloatArrayList positions : vertices.values()) {
            size += (long) positions.size() * Float.BYTES + 6L * Integer.BYTES * positions.size() / (4 * STRIDE);
        }
        return size;
    }
}
