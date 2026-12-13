package com.angelavatar.mods.vision;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;

public final class BlockPanoramaTest {
    private static BlockPanorama.Cell solid(String id) {
        return new BlockPanorama.Cell(id, Shapes.block(), Shapes.block());
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void run() {
        var origin = new BlockPos(20, 64, -10);
        var eye = new Vec3(20.5, 65.5, -9.5);
        var blocks = new HashMap<BlockPos, BlockPanorama.Cell>();
        var stone = solid("stone");
        var seen = new HashSet<BlockPos>();
        var scan = new BlockPanorama(origin, eye, 4, pos -> {
            check(seen.add(pos.immutable()), "同一格重复读取");
            return blocks.getOrDefault(pos, BlockPanorama.AIR);
        });
        // 四个方向、脚下、头顶及被遮住的第二层。
        var head = origin.above();
        blocks.put(head.north(), stone);
        blocks.put(head.north(2), solid("hidden"));
        blocks.put(head.south(), new BlockPanorama.Cell("glass", Shapes.block(), Shapes.empty()));
        blocks.put(head.south(2), solid("table"));
        blocks.put(head.west(), BlockPanorama.UNKNOWN);
        blocks.put(head.west(2), solid("unloaded"));
        var slab = Shapes.box(0, 0, 0, 1, 0.6, 1);
        blocks.put(head.east(), new BlockPanorama.Cell("slab", slab, slab));
        blocks.put(head.east(2), solid("partial"));
        blocks.put(origin.below(), stone);
        blocks.put(origin.below(2), solid("ore"));
        blocks.put(head.above(), solid("ceiling"));
        var result = scan.collect();
        check(seen.size() == 729, "半径四格的完整立方体");
        check(result.get("non_air_blocks").equals(7) && result.get("block_types").equals(6), "可见方块统计 " + result);
        var counts = (List<?>) result.get("counts");
        check(counts.getFirst().equals(Map.of("block", "stone", "count", 2)), "同类数量汇总");
        var samples = (List<?>) result.get("samples");
        check(samples.size() == 6 && samples.contains(Map.of("block", "stone", "dx", 0, "dy", 1, "dz", -1)),
                "同类取最近位置且偏移以脚为原点");
        check(samples.contains(Map.of("block", "partial", "dx", 2, "dy", 1, "dz", 0)), "部分遮挡应补测");
        check(samples.contains(Map.of("block", "table", "dx", 0, "dy", 1, "dz", 2)), "透明方块后方可见");
        var many = new BlockPanorama(origin, eye, 1, p -> new BlockPanorama.Cell(
                p.toShortString(), Shapes.block(), Shapes.empty())).collect();
        check(many.get("block_types").equals(27) && ((List<?>) many.get("counts")).size() == 24
                && ((List<?>) many.get("samples")).size() == 16, "分别截断且保留总数");
        var floor = new BlockPanorama(origin, eye, 4, p -> p.getY() < origin.getY() ? stone : BlockPanorama.AIR).collect();
        check(floor.get("non_air_blocks").equals(81), "四层地面只应看到表层 " + floor);
    }
}
