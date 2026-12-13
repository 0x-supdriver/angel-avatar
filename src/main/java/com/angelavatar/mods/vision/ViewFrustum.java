package com.angelavatar.mods.vision;

import java.util.function.Predicate;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 以眼睛为顶点的水平扇区。中心方位角从正北（-Z）起顺时针增加，东、南、西分别为 90°、180°、270°。
 * 每次观察只有一个固定方位。两侧平面平行于 Y 轴，高度只影响三维视距和遮挡。
 * 同一次观察复用侧平面，每个目标无需再计算角度或开方。
 */
public final class ViewFrustum {
    private static final double EPS = 1e-9;
    private final Vec3 eye;
    private final double bearing;
    private final Vec3 farCenter;
    private final Vec3[] planes;
    private final double rangeSquared;

    /** bearing 为绝对方位角，horizontalFov 为水平全角，单位均为度。 */
    public ViewFrustum(Vec3 eye, double bearing, double horizontalFov, double range) {
        if (!Double.isFinite(eye.x) || !Double.isFinite(eye.y) || !Double.isFinite(eye.z)
                || !Double.isFinite(bearing) || !(horizontalFov > 0 && horizontalFov < 180)
                || !(range > 0 && Double.isFinite(range * range))) {
            throw new IllegalArgumentException("视点和方位须有限，水平视场角须在 (0, 180) 度内，视距须为有限正数");
        }
        this.eye = eye;
        this.bearing = (bearing % 360 + 360) % 360;
        rangeSquared = range * range;
        double angle = Math.toRadians(this.bearing);
        double half = Math.toRadians(horizontalFov * 0.5);
        Vec3 forward = new Vec3(Math.sin(angle), 0, -Math.cos(angle));
        Vec3 right = new Vec3(-forward.z, 0, forward.x);
        farCenter = eye.add(forward.scale(range));
        // 两个单位法线朝向扇区内部。左右边界上的点均可见。
        Vec3 along = forward.scale(Math.sin(half));
        Vec3 across = right.scale(Math.cos(half));
        planes = new Vec3[]{along.add(across), along.subtract(across)};
    }

    /** 本次观察的绝对中心方位角，范围 [0, 360)。 */
    public double bearing() { return bearing; }

    public boolean contains(Vec3 point) {
        double x = point.x - eye.x, y = point.y - eye.y, z = point.z - eye.z;
        if (!(x * x + y * y + z * z <= rangeSquared + EPS)) return false;
        // 正上方、正下方无水平方位，任意中心角都可见。视点自身除外。
        if (x == 0 && z == 0) return y != 0;
        for (Vec3 n : planes) {
            if (n.x * x + n.z * z < -EPS) return false;
        }
        return true;
    }

    /** 保守初筛。只在整个包围盒超距或位于某个侧平面外时排除。 */
    public boolean mayIntersect(AABB box) {
        if (box.distanceToSqr(eye) > rangeSquared + EPS) return false;
        for (Vec3 n : planes) {
            double x = (n.x >= 0 ? box.maxX : box.minX) - eye.x;
            double z = (n.z >= 0 ? box.maxZ : box.minZ) - eye.z;
            if (n.x * x + n.z * z < -EPS) return false;
        }
        return true;
    }

    /**
     * 对视锥内的样本逐个做遮挡测试，首个可见点立即返回。优先测中心和可选的目标眼睛，
     * 再测最近点、视轴交点及内缩的八角。有限采样可能漏掉只露出细缝的目标。
     */
    boolean visible(AABB box, Vec3 targetEye, Predicate<Vec3> clear) {
        if (!mayIntersect(box)) return false;
        // AABB.contains 包含最小面。仅贴着一面时仍须检查朝向，避免看到背后的方块。
        if (eye.x > box.minX && eye.x < box.maxX && eye.y > box.minY && eye.y < box.maxY
                && eye.z > box.minZ && eye.z < box.maxZ) return true;
        Vec3 center = box.getCenter();
        if (contains(center) && clear.test(center)) return true;
        if (targetEye != null && !targetEye.equals(center) && contains(targetEye) && clear.test(targetEye)) return true;
        if (box.minX == box.maxX && box.minY == box.maxY && box.minZ == box.maxZ) return false;
        Vec3 nearest = new Vec3(Math.clamp(eye.x, box.minX, box.maxX),
                Math.clamp(eye.y, box.minY, box.maxY), Math.clamp(eye.z, box.minZ, box.maxZ));
        if (contains(nearest) && clear.test(nearest)) return true;
        // 大型实体可横跨整个视野，所有角点和中心却都在视野外。
        // 中心方位覆盖所有高度，在目标最近的高度切片上求交。
        Vec3 axis = box.clip(new Vec3(eye.x, nearest.y, eye.z),
                new Vec3(farCenter.x, nearest.y, farCenter.z)).orElse(null);
        if (axis != null && !axis.equals(nearest) && contains(axis) && clear.test(axis)) return true;
        double dx = (box.maxX - box.minX) * 0.49;
        double dy = (box.maxY - box.minY) * 0.49;
        double dz = (box.maxZ - box.minZ) * 0.49;
        for (int i = 0; i < 8; i++) {
            Vec3 corner = center.add((i & 1) == 0 ? -dx : dx, (i & 2) == 0 ? -dy : dy, (i & 4) == 0 ? -dz : dz);
            if (contains(corner) && clear.test(corner)) return true;
        }
        return false;
    }
}
