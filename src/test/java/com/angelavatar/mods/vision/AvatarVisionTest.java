package com.angelavatar.mods.vision;

import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class AvatarVisionTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void run() {
        Vec3 eye = new Vec3(12.5, 64.5, -2.5);
        var view = new ViewFrustum(eye, 180, 90, 16);
        check(view.contains(eye.add(0, 0, 16)), "视距边界");
        check(!view.contains(eye.add(1, 0, 16)), "使用三维距离");
        check(!view.contains(eye) && !view.contains(eye.add(0, 0, -1)), "视点和身后");
        check(!view.contains(eye.add(Double.NaN, 0, 1)), "无效坐标");
        var north = new ViewFrustum(eye, 0, 90, 16);
        check(north.contains(eye.add(0, 0, -1)) && !north.contains(eye.add(0, 0, 1)), "北为零度");
        check(view.contains(eye.add(0, 0, 1)), "不同观察实例的中心角独立");
        for (int sign : new int[]{-1, 1}) {
            check(view.contains(eye.add(sign * 4, sign * 12, 4)), "水平边界不受高度影响");
            check(!view.contains(eye.add(sign * 4.01, sign * 12, 4)), "高低处仍有水平限制");
            check(view.contains(eye.add(0, sign * 15, 0.1)), "大仰角和大俯角");
            check(view.contains(eye.add(0, sign * 16, 0)), "正上方和正下方");
            check(!view.contains(eye.add(0, sign * 17, 0)), "垂直方向保留视距");
            var side = new ViewFrustum(eye, sign * 90, 90, 16);
            check(side.contains(eye.add(sign, 0, 0)) && !side.contains(eye.add(-sign, 0, 0)), "东为90度，西为270度");
            check(side.bearing() == (sign > 0 ? 90 : 270), "负角归一化");
            var highBox = AABB.ofSize(eye.add(0, sign * 12, 1), 1, 1, 1);
            check(view.visible(highBox, null, p -> true), "高低处包围盒可见");
            check(!view.visible(highBox, null, p -> false), "高低处仍受遮挡");
        }
        var wrapped = new ViewFrustum(eye, 719, 10, 16);
        check(wrapped.bearing() == 359 && wrapped.contains(eye.add(0.1, 0, -5)), "跨越正北");
        check(!wrapped.contains(eye.add(1, 0, -5)), "跨零后仍受视场限制");
        for (double invalid : new double[]{0, -1, 180, Double.NaN, Double.POSITIVE_INFINITY}) {
            try {
                new ViewFrustum(eye, 0, invalid, 16);
                throw new AssertionError("无效视场角");
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }

        var calls = new AtomicInteger();
        for (var offset : new Vec3[]{new Vec3(0, 0, -3), new Vec3(6, 0, 3), new Vec3(0, 0, 20)}) {
            var outside = AABB.ofSize(eye.add(offset), 1, 1, 1);
            check(!view.visible(outside, null, p -> { throw new AssertionError("初筛失败不应射线检测"); }), "剔除");
        }
        var box = AABB.ofSize(eye.add(0, 0, 5), 1, 2, 1);
        check(view.visible(box, null, p -> calls.incrementAndGet() == 1) && calls.get() == 1, "首点可见早停");
        check(!view.visible(box, null, p -> false), "整面墙遮挡");
        check(view.visible(box, eye.add(0, 0.8, 5), p -> p.y > eye.y + 0.7), "半墙上露头");
        check(view.visible(box, null, p -> p.x > eye.x + 0.45), "侧边局部可见");
        check(view.visible(AABB.ofSize(eye.add(5.2, 0, 5), 1, 1, 1), null, view::contains), "中心出界仍有一部分可见");
        check(view.visible(AABB.ofSize(eye.add(0, 0, 16.4), 1, 1, 1), null, view::contains), "近表面仍在范围内");
        check(view.visible(AABB.ofSize(eye, 1, 1, 1), null, p -> false), "观察点在包围盒内部");

        var touching = AABB.ofSize(eye.add(0, 0, 0.5), 1, 1, 1);
        var backwards = north;
        check(!backwards.visible(touching, null, p -> true), "贴着方块背向观察");
        // 同一条射线经过下半砖的上方，但不能穿过完整方块。
        var wall = new BlockPos(12, 64, 0);
        var half = net.minecraft.world.phys.shapes.Shapes.box(0, 0, 0, 1, 0.5, 1);
        var full = net.minecraft.world.phys.shapes.Shapes.block();
        Vec3 high = eye.add(0, 0.35, 5);
        check(AvatarVision.clearPath(eye, high, null,
                (pos, point) -> wall.equals(pos) && half.clip(eye, point, pos) != null), "半砖上方可见");
        check(!AvatarVision.clearPath(eye, high, null,
                (pos, point) -> wall.equals(pos) && full.clip(eye, point, pos) != null), "完整方块阻断视线");

        var end = eye.add(0, 0, 5);
        var target = BlockPos.containing(end);
        check(AvatarVision.clearPath(eye, end, target, (pos, point) -> pos.equals(target)), "方块自身可见");
        check(!AvatarVision.clearPath(eye, end, null, (pos, point) -> pos.equals(target)), "实体后方射线的终点检查");
        check(!AvatarVision.clearPath(eye, end, target, (pos, point) -> {
            check(pos.getZ() <= 0, "首个遮挡必须早停");
            return pos.getZ() == 0;
        }), "前方墙体遮挡目标");
        check(AvatarVision.clearPath(eye, end, null, (pos, point) -> false), "无遮挡");
    }
}
