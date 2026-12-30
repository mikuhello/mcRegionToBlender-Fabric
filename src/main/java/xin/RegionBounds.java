package xin;

import java.math.BigDecimal;

record RegionBounds(double x, double y, double z, BigDecimal chunks) {
    double radiusSquared() {
        double blocks = chunks.doubleValue() * 16;
        return blocks * blocks;
    }

    boolean contains(int blockX, int blockY, int blockZ, double squared) {
        double dx = blockX + 0.5 - x;
        double dy = blockY + 0.5 - y;
        double dz = blockZ + 0.5 - z;
        return dx * dx + dy * dy + dz * dz <= squared;
    }

    boolean intersects(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        double dx = difference(x, minX, maxX);
        double dy = difference(y, minY, maxY);
        double dz = difference(z, minZ, maxZ);
        return dx * dx + dy * dy + dz * dz <= radiusSquared();
    }

    private static double difference(double center, int min, int max) {
        return Math.max(0, Math.max(min + 0.5 - center, center - (max + 0.5)));
    }
}
