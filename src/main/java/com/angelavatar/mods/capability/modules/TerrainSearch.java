package com.angelavatar.mods.capability.modules;

import java.util.List;
import net.minecraft.world.phys.Vec3;
import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;

/**
 * 单次搜索的可选扩展。沿用普通 A* 的坐标索引、堆、关闭集和父指针。
 * 只记录当前最优父边的动作及累计预算，不复制或修改世界快照。
 */
final class TerrainSearch {
    static final int LIMIT = 1600;
    static final int MAX_EDITS = 4;
    static final double WEIGHT = 1.10;
    enum Action { WALK, BRIDGE, PILLAR, DIG_FEET, DIG_HEAD, DIG_BOTH }
    record Step(Vec3 point, Action action) {}
    record Plan(List<Step> steps, boolean complete) {}

    private final byte[] costs;
    private final byte[] edits, placed;
    private final Action[] actions;
    private final int blocks;
    final Vec3 origin;
    int root;
    boolean complete;
    private double closestH;
    private int closest;

    void seed(int start, double h) {
        closest = root = start;
        closestH = h;
    }

    void consider(int id, double h) {
        if (h < closestH) {
            closestH = h;
            closest = id;
        }
    }

    // 展开上限也要考虑已入堆但还没弹出的节点。
    int partial(boolean limited) {
        // 完整搜索确认是死路时，不能仅为靠近终点就破墙。到达预算边界才允许分段施工。
        if (limited || edits[closest] == MAX_EDITS || (blocks > 0 && placed[closest] == blocks)) {
            return closest;
        }
        return root;
    }

    TerrainSearch(byte[] costs, int blocks, Vec3 origin) {
        this.costs = costs;
        this.blocks = Math.min(blocks, MAX_EDITS);
        this.origin = origin;
        edits = new byte[costs.length];
        placed = new byte[costs.length];
        actions = new Action[costs.length];
    }

    boolean canPlace(int id) {
        return edits[id] < MAX_EDITS && placed[id] < blocks;
    }

    void link(int parent, int child, Action action) {
        edits[child] = (byte) (edits[parent] + (action == Action.WALK ? 0 : 1));
        placed[child] = (byte) (placed[parent] + (action == Action.PILLAR || action == Action.BRIDGE ? 1 : 0));
        actions[child] = action;
    }

    // 虚拟根的安全邻格由普通移动边生成，共享一次去重。保留跳跃、下落等附加成本。
    double initialCorrection(VoxelGrid grid, int x, int y, int z) {
        double dx = x + 0.5 - origin.x, dz = z + 0.5 - origin.z;
        double horizontal = Math.hypot(x - grid.xOf(root), z - grid.zOf(root));
        return Math.sqrt(dx*dx + dz*dz + (y-origin.y)*(y-origin.y)) - horizontal;
    }

    Action dig(VoxelGrid grid, int id, int x, int y, int z) {
        if (edits[id] >= MAX_EDITS || !grid.inBounds(x, y + 1, z)
                || grid.get(x, y - 1, z) != CELL_SOLID) return null;
        int feet = grid.indexOf(x, y, z), head = grid.indexOf(x, y + 1, z);
        if (costs[feet] == 0 && grid.get(x, y, z) != CELL_OPEN) return null;
        if (costs[head] == 0 && grid.get(x, y + 1, z) != CELL_OPEN) return null;
        if (costs[feet] > 0) return costs[head] > 0 ? Action.DIG_BOTH : Action.DIG_FEET;
        return costs[head] > 0 ? Action.DIG_HEAD : null;
    }

    int cost(VoxelGrid grid, int x, int y, int z) {
        return Math.max(costs[grid.indexOf(x, y, z)], costs[grid.indexOf(x, y + 1, z)]);
    }

    Plan plan(VoxelGrid grid, GridPoint goal, int drop) {
        var start = net.minecraft.core.BlockPos.containing(origin);
        var points = searchGrid(grid, start.getX(), start.getY(), start.getZ(),
                goal.x(), goal.y(), goal.z(), drop, LIMIT, this);
        var steps = points.stream().map(p -> new Step(new Vec3(p.x()+0.5, p.y(), p.z()+0.5),
                actions[grid.indexOf(p.x(), p.y(), p.z())])).toList();
        return new Plan(steps, complete);
    }
}
