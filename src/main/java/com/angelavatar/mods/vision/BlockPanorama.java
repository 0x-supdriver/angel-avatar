package com.angelavatar.mods.vision;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import com.angelavatar.mods.entity.AngelFakePlayer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * query_blocks 的 360° 环视。范围仍为以脚下坐标为中心的立方体，视线从眼睛出发。
 * 全周没有单一朝向，直接复用 AvatarVision 的遮挡检测，不拼接多个视锥或触发转头。
 * 每次调用独立缓存范围内的格子，扫描结束后释放，无跨 tick 失效问题。
 */
public final class BlockPanorama {
    private static final int MAX_TYPES = 24;
    private static final int MAX_SAMPLES = 16;
    record Cell(String id, VoxelShape outline, VoxelShape visual) {}
    static final Cell AIR = new Cell(null, Shapes.empty(), Shapes.empty());
    static final Cell UNKNOWN = new Cell(null, Shapes.empty(), Shapes.block());

    private final BlockPos center;
    private final Vec3 eye;
    private final int radius;
    private final int side;
    private final Cell[] cells;
    private final Function<BlockPos, Cell> read;

    public static Map<String, Object> scan(AngelFakePlayer player, int radius) {
        var level = player.level();
        var context = CollisionContext.of(player);
        return new BlockPanorama(player.blockPosition(), player.getEyePosition(), radius, pos -> {
            if (!level.isLoaded(pos)) return UNKNOWN;
            var state = level.getBlockState(pos);
            if (state.isAir()) return AIR;
            var outline = state.getShape(level, pos, context);
            // 水和岩浆通常没有可选中轮廓，仍可作为目标，沿用视觉形状判定遮挡。
            if (outline.isEmpty() && !state.getFluidState().isEmpty()) {
                outline = state.getFluidState().getShape(level, pos);
            }
            return new Cell(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),
                    outline, state.getVisualShape(level, pos, context));
        }).collect();
    }

    BlockPanorama(BlockPos center, Vec3 eye, int radius, Function<BlockPos, Cell> read) {
        if (radius < 1 || radius > 4) throw new IllegalArgumentException("环视半径须为 1 到 4 格");
        this.center = center;
        this.eye = eye;
        this.radius = radius;
        this.read = read;
        side = 2 * radius + 1;
        cells = new Cell[side * side * side];
    }

    private Cell cell(BlockPos pos) {
        int x = pos.getX() - center.getX() + radius;
        int y = pos.getY() - center.getY() + radius;
        int z = pos.getZ() - center.getZ() + radius;
        // 半径为 1 时眼睛可能位于扫描区外，沿途仍需检查遮挡。
        if (x < 0 || x >= side || y < 0 || y >= side || z < 0 || z >= side) return read.apply(pos);
        int index = (x * side + y) * side + z;
        if (cells[index] == null) cells[index] = read.apply(pos);
        return cells[index];
    }

    private boolean blocksView(BlockPos pos, Vec3 point) {
        var shape = cell(pos).visual();
        return !shape.isEmpty() && shape.clip(eye, point, pos) != null;
    }

    /** 射线进入目标格必经一个朝向观察者的面。仅当这些面全部紧贴完整遮挡物时提前剔除。 */
    private boolean sealed(BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (eye.x < x && cell(pos.west()).visual() != Shapes.block()) return false;
        if (eye.x > x + 1 && cell(pos.east()).visual() != Shapes.block()) return false;
        if (eye.y < y && cell(pos.below()).visual() != Shapes.block()) return false;
        if (eye.y > y + 1 && cell(pos.above()).visual() != Shapes.block()) return false;
        if (eye.z < z && cell(pos.north()).visual() != Shapes.block()) return false;
        if (eye.z > z + 1 && cell(pos.south()).visual() != Shapes.block()) return false;
        return eye.x < x || eye.x > x + 1 || eye.y < y || eye.y > y + 1 || eye.z < z || eye.z > z + 1;
    }

    private boolean visible(BlockPos pos, VoxelShape outline) {
        if (outline.isEmpty() || sealed(pos)) return false;
        var bounds = outline.bounds();
        Vec3 middle = bounds.getCenter();
        // 先看朝向眼睛的面心，避免整片地板或墙壁的相邻方块挡住中心射线。
        double x = eye.x - pos.getX() - middle.x;
        double y = eye.y - pos.getY() - middle.y;
        double z = eye.z - pos.getZ() - middle.z;
        double dx = (bounds.maxX - bounds.minX) * 0.5;
        double dy = (bounds.maxY - bounds.minY) * 0.5;
        double dz = (bounds.maxZ - bounds.minZ) * 0.5;
        if (Math.abs(y) > dy && clear(pos, outline, middle.add(0, Math.copySign(dy * 0.998, y), 0))) return true;
        if (Math.abs(x) > dx && clear(pos, outline, middle.add(Math.copySign(dx * 0.998, x), 0, 0))) return true;
        if (Math.abs(z) > dz && clear(pos, outline, middle.add(0, 0, Math.copySign(dz * 0.998, z)))) return true;
        if (clear(pos, outline, middle)) return true;
        // 部分遮挡时补测主面的四个内缩角，每格最多八条射线。
        dx *= 0.9;
        dy *= 0.9;
        dz *= 0.9;
        for (int i = 0; i < 4; i++) {
            int a = (i & 1) == 0 ? -1 : 1;
            int b = (i & 2) == 0 ? -1 : 1;
            Vec3 corner;
            if (Math.abs(x) >= Math.max(Math.abs(y), Math.abs(z))) {
                corner = middle.add(Math.copySign(dx, x), a * dy, b * dz);
            } else if (Math.abs(y) >= Math.abs(z)) {
                corner = middle.add(a * dx, Math.copySign(dy, y), b * dz);
            } else {
                corner = middle.add(a * dx, b * dy, Math.copySign(dz, z));
            }
            if (clear(pos, outline, corner)) return true;
        }
        return false;
    }

    private boolean clear(BlockPos pos, VoxelShape outline, Vec3 sample) {
        if (outline != Shapes.block()) sample = outline.closestPointTo(sample).orElseThrow();
        Vec3 point = sample.add(pos.getX(), pos.getY(), pos.getZ());
        return AvatarVision.clearPath(eye, point, pos, this::blocksView);
    }

    private static final class Group {
        final String id;
        int count;
        double distance = Double.POSITIVE_INFINITY;
        BlockPos nearest;

        Group(String id) { this.id = id; }
    }

    Map<String, Object> collect() {
        Map<String, Group> groups = new HashMap<>();
        int total = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius),
                center.offset(radius, radius, radius))) {
            var candidate = cell(pos);
            if (candidate.id() == null || !visible(pos, candidate.outline())) continue;
            total++;
            var group = groups.computeIfAbsent(candidate.id(), Group::new);
            group.count++;
            double distance = pos.distToCenterSqr(eye);
            if (distance < group.distance) {
                group.distance = distance;
                group.nearest = pos.immutable();
            }
        }
        var ordered = new ArrayList<>(groups.values());
        var nearestFirst = Comparator.comparingDouble((Group g) -> g.distance).thenComparing(g -> g.id);
        ordered.sort(Comparator.comparingInt((Group g) -> g.count).reversed().thenComparing(nearestFirst));
        var counts = ordered.stream().limit(MAX_TYPES).map(g -> Map.of("block", g.id, "count", g.count)).toList();
        ordered.sort(nearestFirst);
        var samples = ordered.stream().limit(MAX_SAMPLES).map(g -> {
            var offset = g.nearest.subtract(center);
            return Map.of("block", g.id, "dx", offset.getX(), "dy", offset.getY(), "dz", offset.getZ());
        }).toList();
        return Map.of("radius", radius, "center", Map.of("x", center.getX(), "y", center.getY(), "z", center.getZ()),
                "non_air_blocks", total, "block_types", groups.size(), "counts", counts, "samples", samples);
    }
}
