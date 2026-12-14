package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CompletableFuture;
import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;

/** 在主线程拍摄有界快照，后台线程只接收普通体素与已过滤的挖掘代价。 */
final class TerrainSnapshot {
    private static final int PAD = 6, WIDTH = 36, GUARD = 3;
    private TerrainSnapshot() {}

    static int min(int start, int goal) {
        int span = Math.min(WIDTH, Math.abs(goal - start) + 1 + 2 * PAD);
        int back = Math.max(1, (span - 1 - Math.abs(goal - start)) / 2);
        return goal >= start ? start - back : start + back + 1 - span;
    }

    static int size(int start, int goal) {
        return Math.min(WIDTH, Math.abs(goal - start) + 1 + 2 * PAD);
    }

    static CompletableFuture<TerrainSearch.Plan> capture(AngelFakePlayer player, BlockPos goal, int drop, int blocks, boolean mine) {
        Level level = player.level();
        BlockPos start = player.blockPosition();
        Vec3 origin = player.position();
        int sx = size(start.getX(), goal.getX()), sy = size(start.getY(), goal.getY());
        int sz = size(start.getZ(), goal.getZ());
        byte[] cells = new byte[sx * sy * sz], costs = new byte[cells.length];
        var grid = new VoxelGrid(min(start.getX(), goal.getX()), min(start.getY(), goal.getY()),
                min(start.getZ(), goal.getZ()), sx, sy, sz, cells, MovementProfile.capture(player));
        // 保护区比搜索框多一圈，边界外的灯和装饰也要计入。每个位置最多读取一次。
        int pitch = sx + 2 * GUARD, layer = pitch * (sz + 2 * GUARD);
        boolean[] protectedCells = new boolean[layer * (sy + 2 * GUARD)];
        var cursor = new BlockPos.MutableBlockPos();
        for (int y = -GUARD; y < sy + GUARD; y++) {
            for (int z = -GUARD; z < sz + GUARD; z++) {
                for (int x = -GUARD; x < sx + GUARD; x++) {
                    cursor.set(grid.minX + x, grid.minY + y, grid.minZ + z);
                    int i = (y + GUARD)*layer + (z + GUARD)*pitch + x + GUARD;
                    boolean known = level.isLoaded(cursor) && !level.isOutsideBuildHeight(cursor);
                    BlockState state = known ? level.getBlockState(cursor) : null;
                    protectedCells[i] = !known || protectedArea(state);
                    if (x < 0 || x >= sx || y < 0 || y >= sy || z < 0 || z >= sz) continue;
                    int id = (y * sz + z) * sx + x;
                    cells[id] = known ? classify(level, cursor, state) : CELL_BARRIER;
                    if (mine && cells[id] == CELL_SOLID && !protectedCells[i]) costs[id] = digCost(state);
                }
            }
        }
        var target = new GridPoint(goal.getX(), goal.getY(), goal.getZ());
        return CompletableFuture.supplyAsync(() -> {
            for (int id = 0; id < costs.length; id++) {
                if (costs[id] == 0) continue;
                int center = (id / (sx * sz) + GUARD)*layer + (id / sx % sz + GUARD)*pitch + id % sx + GUARD;
                if (nearProtected(protectedCells, center, pitch, layer)) costs[id] = 0;
            }
            return new TerrainSearch(costs, blocks, origin).plan(grid, target, drop);
        }, EXECUTOR);
    }

    static boolean nearProtected(boolean[] flags, int center, int pitch, int layer) {
        for (int dy = -GUARD; dy <= GUARD; dy++)
            for (int dz = -GUARD; dz <= GUARD; dz++)
                for (int dx = -GUARD; dx <= GUARD; dx++)
                    if (flags[center + dy*layer + dz*pitch + dx]) return true;
        return false;
    }

    // 只允许已知自然材料，未知模组、玻璃、门、床、红石和机器默认没有挖掘边。
    private static byte digCost(BlockState s) {
        if (s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.COARSE_DIRT)
                || s.is(Blocks.SAND) || s.is(Blocks.RED_SAND) || s.is(Blocks.GRAVEL)
                || s.is(BlockTags.LEAVES)) return 10;
        if (s.is(Blocks.STONE) || s.is(Blocks.DEEPSLATE) || s.is(Blocks.NETHERRACK)
                || s.is(Blocks.GRANITE) || s.is(Blocks.DIORITE) || s.is(Blocks.ANDESITE)
                || s.is(BlockTags.LOGS)) return 25;
        return 0;
    }

    private static boolean protectedArea(BlockState s) {
        if (s.isAir()) return false;
        if (s.hasBlockEntity() || s.getLightEmission() > 0 || s.isSignalSource()
                || s.is(BlockTags.DOORS) || s.is(BlockTags.BEDS) || s.is(BlockTags.PLANKS)
                || s.is(BlockTags.STAIRS) || s.is(BlockTags.SLABS) || s.is(BlockTags.FENCES)
                || s.is(BlockTags.TRAPDOORS) || s.is(BlockTags.FENCE_GATES)) return true;
        String name = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        return name.contains("glass") || name.contains("redstone") || name.contains("brick")
                || name.contains("carpet") || name.contains("concrete") || name.contains("lantern")
                || name.contains("torch") || name.contains("wool") || name.contains("polished")
                || name.contains("terracotta") || name.contains("banner") || name.contains("chiseled");
    }

    static boolean mayDig(Level level, BlockPos pos) {
        if (!level.isLoaded(pos) || digCost(level.getBlockState(pos)) == 0) return false;
        for (var p : BlockPos.betweenClosed(pos.offset(-GUARD, -GUARD, -GUARD), pos.offset(GUARD, GUARD, GUARD))) {
            if (!level.isLoaded(p) || level.isOutsideBuildHeight(p) || protectedArea(level.getBlockState(p))) return false;
        }
        return true;
    }
}
