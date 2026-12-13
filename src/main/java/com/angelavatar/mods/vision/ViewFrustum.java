package com.angelavatar.mods.vision;

import java.util.function.Predicate;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 矩形透视视锥，另以眼睛到目标的欧氏距离限制视距。只做几何运算，不访问世界。
 * Minecraft 中 yaw=0 朝 +Z，yaw=90 朝 -X，正 pitch 向下。
 * 四个侧平面的法线朝内，点在所有平面内侧且位于眼前才入选。
 * 同一次观察复用基向量和侧平面，每个目标无需再计算角度或开方。
 */
public final class ViewFrustum {
    private static final double EPS = 1e-9;
    private final Vec3 eye;
    private final Vec3 forward;
    private final Vec3 farCenter;
    private final Vec3[] planes;
    private final double rangeSquared;

    /** 角度均为度，水平和垂直视场角均为完整张角。 */
    public ViewFrustum(Vec3 eye, double yaw, double pitch, double horizontalFov, double verticalFov, double range) {
        if (!Double.isFinite(eye.x) || !Double.isFinite(eye.y) || !Double.isFinite(eye.z)
                || !Double.isFinite(yaw) || !Double.isFinite(pitch)
                || !(horizontalFov > 0 && horizontalFov < 180 && verticalFov > 0 && verticalFov < 180)
                || !(range > 0 && Double.isFinite(range * range))) {
            throw new IllegalArgumentException("视点和朝向须有限，视场角须在 (0, 180) 度内，视距须为有限正数");
        }
        this.eye = eye;
        rangeSquared = range * range;
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        double sy = Math.sin(y), cy = Math.cos(y), cp = Math.cos(p);
        forward = new Vec3(-sy * cp, -Math.sin(p), cy * cp);
        farCenter = eye.add(forward.scale(range));
        // 直接从 yaw 构造横轴，垂直仰视或俯视时仍然有效。
        Vec3 lateral = new Vec3(cy, 0, sy);
        Vec3 up = forward.cross(lateral);
        Vec3 horizontal = forward.scale(Math.tan(Math.toRadians(horizontalFov * 0.5)));
        Vec3 vertical = forward.scale(Math.tan(Math.toRadians(verticalFov * 0.5)));
        planes = new Vec3[]{horizontal.add(lateral), horizontal.subtract(lateral),
                vertical.add(up), vertical.subtract(up)};
    }

    public boolean contains(Vec3 point) {
        double x = point.x - eye.x, y = point.y - eye.y, z = point.z - eye.z;
        if (!(x * x + y * y + z * z <= rangeSquared + EPS)) return false;
        if (forward.x * x + forward.y * y + forward.z * z <= 0) return false;
        for (Vec3 n : planes) {
            if (n.x * x + n.y * y + n.z * z < -EPS) return false;
        }
        return true;
    }

    /** 保守初筛。只在整个包围盒超距或位于某个侧平面外时排除。 */
    public boolean mayIntersect(AABB box) {
        if (box.distanceToSqr(eye) > rangeSquared + EPS) return false;
        for (Vec3 n : planes) {
            double x = (n.x >= 0 ? box.maxX : box.minX) - eye.x;
            double y = (n.y >= 0 ? box.maxY : box.minY) - eye.y;
            double z = (n.z >= 0 ? box.maxZ : box.minZ) - eye.z;
            if (n.x * x + n.y * y + n.z * z < -EPS) return false;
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
        Vec3 axis = box.clip(eye, farCenter).orElse(null);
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
