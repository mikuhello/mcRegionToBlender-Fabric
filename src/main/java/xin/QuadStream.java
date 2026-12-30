package xin;

import com.mojang.blaze3d.vertex.VertexConsumer;

final class QuadStream implements VertexConsumer {
    @FunctionalInterface
    interface Output {
        void quad(float[] position, float[] uv, int[] color);
    }

    private final Output output;
    private final float[] positions = new float[12];
    private final float[] uv = new float[8];
    private final int[] tint = new int[4];
    private int index;
    private boolean pending;
    private float x;
    private float y;
    private float z;

    QuadStream(Output output) {
        this.output = output;
    }

    void begin(float x, float y, float z) {
        index = 0;
        pending = false;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    void endVertex() {
        if (!pending) {
            return;
        }
        pending = false;
        if (++index == 4) {
            output.quad(positions, uv, tint);
            index = 0;
        }
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        endVertex();
        positions[index * 3] = this.x + x;
        positions[index * 3 + 1] = this.y + y;
        positions[index * 3 + 2] = this.z + z;
        tint[index] = -1;
        pending = true;
        return this;
    }

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        return setColor(alpha << 24 | red << 16 | green << 8 | blue);
    }

    @Override
    public VertexConsumer setColor(int color) {
        tint[index] = color;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        uv[index * 2] = u;
        uv[index * 2 + 1] = v;
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv3(float u, float v) {
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this;
    }
}
