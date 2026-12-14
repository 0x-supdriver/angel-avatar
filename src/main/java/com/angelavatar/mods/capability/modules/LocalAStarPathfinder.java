package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.capability.modules.TerrainSearch.Action;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

/**
 * 局部 3D 混合增量 A* 寻路器（Hybrid Repair-A*）：
 * <ul>
 *     <li>主线程采集只读体素快照，后台守护线程池异步计算路点，100% 线程安全且零主线程算路开销；</li>
 *     <li>底层采用 {@code ThreadLocal} 扁平数组工作区 + 原生二叉最小堆（零装箱、版本号 O(1) 复位）；</li>
 *     <li>吸收 D* 的“局部感知 + 增量修复”思想：支持前瞻路点健康校验、局部小窗口绕障拼接（失败自动退化全图），
 *     以及动态追击（follow/attack）的尾部局部续接，大幅减少主线程体素快照扫描量。</li>
 * </ul>
 */
public final class LocalAStarPathfinder {

    public static final byte CELL_OPEN = 0;
    public static final byte CELL_SOLID = 1;
    public static final byte CELL_DANGER = 2;
    public static final byte CELL_CLIMBABLE = 3;

    // 栅栏、墙、关闭的栅栏门等碰撞箱高于一格，不能作为上一层的落脚点。
    public static final byte CELL_BARRIER = 4;

    // 关着的栅栏门仅可作为脚部路点，不能充当支撑、头部净空或斜向切角空间。
    public static final byte CELL_GATE_X = 5;
    private static final byte CELL_DOOR_HEAD = 6;
    public static final byte CELL_WATER = 7;

    public static final byte CELL_GATE_Z = 8;

    private static byte gateAxis(BlockState state) {
        return state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                .getAxis() == net.minecraft.core.Direction.Axis.X ? CELL_GATE_X : CELL_GATE_Z;
    }

    private static boolean isGate(byte cell) {
        return cell == CELL_GATE_X || cell == CELL_GATE_Z;
    }

    // 门格必须沿门洞法线平进平出，禁止斜切、侧穿和在门格内拐弯。
    private static boolean allowsGateStep(byte from, byte to, int dx, int dy, int dz) {
        if (!isGate(from) && !isGate(to)) return true;
        if (dy != 0 || Math.abs(dx) + Math.abs(dz) != 1) return false;
        byte axis = dx == 0 ? CELL_GATE_Z : CELL_GATE_X;
        return (!isGate(from) || from == axis) && (!isGate(to) || to == axis);
    }

    private static boolean headClear(byte feet, byte head) {
        return !blocked(head) || (isGate(feet) && head == CELL_DOOR_HEAD);
    }

    private static boolean blocked(byte cell) {
        return cell != CELL_OPEN && cell != CELL_CLIMBABLE && cell != CELL_WATER;
    }

    private static final int MAX_HORIZONTAL_SPAN = 56;
    private static final int MAX_VERTICAL_SPAN = 24;
    static final int HORIZONTAL_PADDING = 16;
    private static final int VERTICAL_PADDING = 5;
    private static final int LOCAL_PATCH_PAD_H = 9;
    private static final int LOCAL_PATCH_PAD_V = 5;
    private static final int LOCAL_PATCH_MAX_EXPANSIONS = 800;
    private static final int TAIL_APPEND_PAD_H = 8;
    private static final int TAIL_APPEND_PAD_V = 4;
    private static final int TAIL_APPEND_MAX_EXPANSIONS = 600;
    private static final double HEURISTIC_WEIGHT = 1.40D;
    private static final double INF = 1.0E18D;

    private static final int[][] CARDINALS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONALS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            r -> {
                Thread t = new Thread(r, "angelavatar-pathfinder");
                t.setDaemon(true);
                return t;
            }
    );

    /** 每条后台寻路线程复用一份扁平数组工作区，避免高并发下的装箱与 GC 抖动。 */
    private static final ThreadLocal<SearchWorkspace> WORKSPACE = ThreadLocal.withInitial(SearchWorkspace::new);

    private LocalAStarPathfinder() {
    }

    /** 纯 Java 网格坐标点，供离线单元测试与异步寻路内部使用。 */
    public record GridPoint(int x, int y, int z) {
    }

    /** 只读内存体素网格快照，可在后台线程安全访问。 */
    public static final class VoxelGrid implements Cells {
        public final int minX, minY, minZ;
        public final int sizeX, sizeY, sizeZ;
        private final byte[] cells;
        final MovementProfile motion;

        public VoxelGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, byte[] cells) {
            this(minX, minY, minZ, sizeX, sizeY, sizeZ, cells, MovementProfile.NORMAL);
        }

        VoxelGrid withMotion(MovementProfile profile) {
            return new VoxelGrid(minX, minY, minZ, sizeX, sizeY, sizeZ, cells, profile);
        }

        VoxelGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, byte[] cells, MovementProfile profile) {
            this.motion = profile;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.cells = cells;
        }

        public int totalCells() {
            return sizeX * sizeY * sizeZ;
        }

        public boolean inBounds(int x, int y, int z) {
            return x >= minX && x < minX + sizeX
                    && y >= minY && y < minY + sizeY
                    && z >= minZ && z < minZ + sizeZ;
        }

        public int indexOf(int x, int y, int z) {
            return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
        }

        public int xOf(int idx) {
            return minX + (idx % sizeX);
        }

        public int zOf(int idx) {
            return minZ + ((idx / sizeX) % sizeZ);
        }

        public int yOf(int idx) {
            return minY + (idx / (sizeX * sizeZ));
        }

        public byte get(int x, int y, int z) {
            if (!inBounds(x, y, z)) {
                // 未采样区域不可通行，也绝不能作为快照底层的支撑面。
                return CELL_BARRIER;
            }
            return cells[indexOf(x, y, z)];
        }

        public boolean isPassable(int x, int y, int z) {
            byte c = get(x, y, z);
            return !blocked(c);
        }

        public boolean isStandable(int x, int y, int z) {
            byte feet = get(x, y, z);
            if (!headClear(feet, get(x, y + 1, z))) {
                return false;
            }
            if (feet == CELL_WATER) {
                return get(x, y + 1, z) == CELL_OPEN;
            }
            if (feet == CELL_CLIMBABLE) {
                return true;
            }
            return (feet == CELL_OPEN || isGate(feet)) && get(x, y - 1, z) == CELL_SOLID;
        }
    }

    /** 零装箱原生最小堆。 */
    private static final class MinHeap {
        private int[] ids = new int[512];
        private double[] keys = new double[512];
        private int size = 0;

        void clear() {
            size = 0;
        }

        boolean isEmpty() {
            return size == 0;
        }

        void push(int id, double key) {
            if (size == ids.length) {
                ids = Arrays.copyOf(ids, ids.length * 2);
                keys = Arrays.copyOf(keys, keys.length * 2);
            }
            int i = size++;
            while (i > 0) {
                int p = (i - 1) >>> 1;
                if (keys[p] <= key) {
                    break;
                }
                ids[i] = ids[p];
                keys[i] = keys[p];
                i = p;
            }
            ids[i] = id;
            keys[i] = key;
        }

        int pop() {
            int res = ids[0];
            int lastId = ids[--size];
            double lastKey = keys[size];
            int i = 0;
            int half = size >>> 1;
            while (i < half) {
                int c = (i << 1) + 1;
                int r = c + 1;
                if (r < size && keys[r] < keys[c]) {
                    c = r;
                }
                if (lastKey <= keys[c]) {
                    break;
                }
                ids[i] = ids[c];
                keys[i] = keys[c];
                i = c;
            }
            if (size > 0) {
                ids[i] = lastId;
                keys[i] = lastKey;
            }
            return res;
        }
    }

    /** 线程局部复用的搜索状态表，通过 {@code curStamp++} 实现 O(1) 重置。 */
    private static final class SearchWorkspace {
        private final TerrainSearch terrain;
        SearchWorkspace() { this(null); }
        SearchWorkspace(TerrainSearch terrain) { this.terrain = terrain; }

        private int[] stamp = new int[0];
        private int[] closedStamp = new int[0];
        private double[] gScore = new double[0];
        private int[] parent = new int[0];
        private int curStamp = 0;
        private final MinHeap heap = new MinHeap();

        void reset(int totalCells) {
            if (stamp.length < totalCells) {
                int cap = Math.max(totalCells, 4096);
                stamp = new int[cap];
                closedStamp = new int[cap];
                gScore = new double[cap];
                parent = new int[cap];
                curStamp = 0;
            }
            curStamp++;
            if (curStamp == Integer.MAX_VALUE) {
                Arrays.fill(stamp, 0);
                Arrays.fill(closedStamp, 0);
                curStamp = 1;
            }
            heap.clear();
        }

        double getG(int id) {
            return stamp[id] == curStamp ? gScore[id] : INF;
        }

        void setG(int id, double g, int p) {
            stamp[id] = curStamp;
            gScore[id] = g;
            parent[id] = p;
        }

        boolean isClosed(int id) {
            return closedStamp[id] == curStamp;
        }

        void markClosed(int id) {
            closedStamp[id] = curStamp;
        }
    }

    /**
     * 在 MC 主线程采集局部体素快照，随后在后台线程池异步执行 3D A* 寻路。
     */
    public static CompletableFuture<List<Vec3>> findPathAsync(
            Level level, BlockPos start, BlockPos goal, int maxSafeDrop, boolean allowBridge
    ) {
        return search(captureSnapshot(level, start, goal), start, goal, maxSafeDrop, allowBridge);
    }

    private static CompletableFuture<List<Vec3>> search(VoxelGrid grid, BlockPos start, BlockPos goal,
                                                         int maxSafeDrop, boolean allowBridge) {
        int safeDrop = Math.max(1, maxSafeDrop);
        int sx = start.getX(), sy = start.getY(), sz = start.getZ();
        int gx = goal.getX(), gy = goal.getY(), gz = goal.getZ();
        return CompletableFuture.supplyAsync(
                () -> findPath(grid, sx, sy, sz, gx, gy, gz, safeDrop, allowBridge),
                EXECUTOR
        );
    }

    private static final int LOCAL_HEIGHT_RADIUS = 8;

    // 只看原快照。相邻格之间有至少四格落差时视为陡坎，避免平地失败也额外读世界。
    private static boolean needsHeight(VoxelGrid grid, int minX, int maxX, int minZ, int maxZ, int sy) {
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                for (int y = grid.minY; y < grid.minY + grid.sizeY; y++) {
                    if (grid.get(x, y, z) == CELL_CLIMBABLE) return true;
                    if (Math.abs(y - sy) > 1 || !grid.isStandable(x, y, z)) continue;
                    for (int[] dir : CARDINALS) {
                        int nx = x + dir[0], nz = z + dir[1];
                        if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                        int depth = 0;
                        while (depth < 4 && grid.get(nx, y - depth - 1, nz) == CELL_OPEN) depth++;
                        if (depth == 4 && grid.isPassable(nx, y, nz)) return true;
                    }
                }
            }
        }
        return false;
    }

    static VoxelGrid expandHeight(VoxelGrid grid, int sx, int sy, int sz,
                                  int worldMinY, int worldMaxY, Cells reader) {
        int minX = Math.max(grid.minX, sx - LOCAL_HEIGHT_RADIUS);
        int maxX = Math.min(grid.minX + grid.sizeX - 1, sx + LOCAL_HEIGHT_RADIUS);
        int minZ = Math.max(grid.minZ, sz - LOCAL_HEIGHT_RADIUS);
        int maxZ = Math.min(grid.minZ + grid.sizeZ - 1, sz + LOCAL_HEIGHT_RADIUS);
        int oldTop = grid.minY + grid.sizeY - 1;
        int top = Math.max(oldTop, Math.min(worldMaxY, sy + LOCAL_HEIGHT_RADIUS + 1));
        // ±8 格指脚部可达高度。上界要读头部净空，下界也要读脚下的真实支撑块。
        int bottom = Math.min(grid.minY, Math.max(worldMinY, sy - LOCAL_HEIGHT_RADIUS - 1));
        // 不裁掉原快照中的远端目标。总高度仍受原有上限约束，优先保留上方净空。
        top = Math.min(top, grid.minY + MAX_VERTICAL_SPAN - 1);
        bottom = Math.max(bottom, top - MAX_VERTICAL_SPAN + 1);
        if (bottom == grid.minY && top == oldTop) return grid;
        if (!needsHeight(grid, minX, maxX, minZ, maxZ, sy)) return grid;

        int layer = grid.sizeX * grid.sizeZ;
        byte[] cells = new byte[layer * (top - bottom + 1)];
        // 外围未采样区域既不可通行，也不能作为支撑面。
        Arrays.fill(cells, CELL_BARRIER);
        System.arraycopy(grid.cells, 0, cells, (grid.minY - bottom) * layer, grid.cells.length);
        VoxelGrid result = new VoxelGrid(grid.minX, bottom, grid.minZ, grid.sizeX,
                top - bottom + 1, grid.sizeZ, cells, grid.motion);
        for (int y = bottom; y <= top; y++) {
            if (y >= grid.minY && y <= oldTop) continue;
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    cells[result.indexOf(x, y, z)] = reader.get(x, y, z);
                }
            }
        }
        return result;
    }

    // 每个移动任务各自记录失败地点，同一处卡住时不反复补采。
    static final class HeightRetry {
        private BlockPos lastExpansion;

        private VoxelGrid expand(Level level, BlockPos start, VoxelGrid grid) {
            if (lastExpansion != null && lastExpansion.distSqr(start) < 16) return grid;
            VoxelGrid expanded = expandHeight(grid, start.getX(), start.getY(), start.getZ(),
                    level.getMinY(), level.getMaxY() + 2, liveCells(level));
            if (expanded != grid) lastExpansion = start.immutable();
            return expanded;
        }

        private CompletableFuture<List<Vec3>> plan(net.minecraft.server.level.ServerLevel level,
                BlockPos start, BlockPos goal, int maxDrop, boolean bridge, boolean retry, MovementProfile motion) {
            VoxelGrid grid = captureSnapshot(level, start, goal).withMotion(motion);
            if (retry) return search(expand(level, start, grid), start, goal, maxDrop, bridge);
            // 首次搜索无路才回到主线程补读；异步搜索不访问世界。
            return search(grid, start, goal, maxDrop, bridge).thenComposeAsync(path -> {
                if (!path.isEmpty()) return CompletableFuture.completedFuture(path);
                VoxelGrid expanded = expand(level, start, grid);
                return expanded == grid ? CompletableFuture.completedFuture(path)
                        : search(expanded, start, goal, maxDrop, bridge);
            }, level.getServer());
        }
    }

    // 玩家中心可以落在栅栏所在格的空隙中。先在主线程按真实碰撞箱找同侧出口，
    // 避免 A* 从不可通行格中心直接穿到栅栏另一侧。
    static CompletableFuture<List<Vec3>> findPathAsync(
            AngelFakePlayer player, BlockPos goal, int maxDrop, boolean allowBridge,
            HeightRetry heights, boolean retry
    ) {
        var level = player.level();
        BlockPos start = player.blockPosition();
        var motion = MovementProfile.capture(player);
        if (classify(level, start) != CELL_BARRIER) {
            return heights.plan(level, start, goal, maxDrop, allowBridge, retry, motion);
        }
        BlockPos exit = null;
        double best = Double.POSITIVE_INFINITY;
        for (int[] dir : CARDINALS) {
            BlockPos side = start.offset(dir[0], 0, dir[1]);
            if (!isStepTraversable(level, start, side, maxDrop, false, motion)) continue;
            Vec3 delta = Vec3.atBottomCenterOf(side).subtract(player.position());
            var sweep = player.getBoundingBox().deflate(1.0E-6D).expandTowards(delta.x, 0, delta.z);
            if (level.getBlockCollisions(player, sweep).iterator().hasNext()) continue;
            double score = delta.length() + Math.sqrt(side.distSqr(goal));
            if (score < best) {
                best = score;
                exit = side;
            }
        }
        if (exit == null) return CompletableFuture.completedFuture(List.of());
        Vec3 first = Vec3.atBottomCenterOf(exit);
        return heights.plan(level, exit, goal, maxDrop, allowBridge, retry, motion).thenApply(path -> {
            List<Vec3> result = new ArrayList<>(path.size() + 1);
            result.add(first);
            result.addAll(path);
            return result;
        });
    }

    static int resumeIndex(List<Vec3> path, AngelFakePlayer player) {
        return classify(player.level(), player.blockPosition()) == CELL_BARRIER
                ? 0 : findResumeWaypointIndex(path, player.position());
    }

    // 上台阶时脚底必须已越过棱边，尤其不能在起跳过程中提前转弯。
    static boolean reachedWaypoint(double distance, double radius, double rise) {
        return distance <= radius && rise <= 0.45D && rise >= -1.2D;
    }

    static boolean beforeGap(List<Vec3> path, int index) {
        if (index + 1 >= path.size()) return false;
        Vec3 a = path.get(index), b = path.get(index + 1);
        return a.y == b.y && (Math.abs(a.x - b.x) > 1 || Math.abs(a.z - b.z) > 1);
    }

    /**
     * 借鉴 D* 的局部增量修复：当主线程前瞻校验发现前方路点被动态障碍阻塞时，主线程仅采集
     * {@code currentPos -> rejoinAnchor} 的小局部快照做绕障拼接（绝不预采全图快照）；
     * 若局部窗口无解则返回空列表，由调用方在下一 tick 优雅退化为全图 {@link #findPathAsync}。
     */
    public static CompletableFuture<List<Vec3>> repairPathAsync(
            Level level, BlockPos currentPos, List<Vec3> oldWaypoints, int curIdx, int brokenIdx,
            BlockPos finalGoal, int maxSafeDrop, boolean allowBridge
    ) {
        return repairPathAsync(level, currentPos, oldWaypoints, curIdx, brokenIdx, finalGoal, maxSafeDrop, allowBridge, MovementProfile.NORMAL);
    }

    static CompletableFuture<List<Vec3>> repairPathAsync(
            Level level, BlockPos currentPos, List<Vec3> oldWaypoints, int curIdx, int brokenIdx,
            BlockPos finalGoal, int maxSafeDrop, boolean allowBridge, MovementProfile motion
    ) {
        int safeDrop = Math.max(1, maxSafeDrop);
        if (oldWaypoints != null && !oldWaypoints.isEmpty() && brokenIdx >= 0 && brokenIdx < oldWaypoints.size()) {
            int rejoinIdx = findRejoinAnchorIndex(level, oldWaypoints, brokenIdx);
            if (rejoinIdx >= 0) {
                Vec3 anchorVec = oldWaypoints.get(rejoinIdx);
                BlockPos anchorPos = BlockPos.containing(anchorVec.x, anchorVec.y, anchorVec.z);
                VoxelGrid localGrid = captureSnapshot(level, currentPos, anchorPos, LOCAL_PATCH_PAD_H, LOCAL_PATCH_PAD_V).withMotion(motion);
                List<Vec3> tailCopy = new ArrayList<>(oldWaypoints.subList(rejoinIdx, oldWaypoints.size()));
                int sx = currentPos.getX(), sy = currentPos.getY(), sz = currentPos.getZ();
                int ax = anchorPos.getX(), ay = anchorPos.getY(), az = anchorPos.getZ();
                return CompletableFuture.supplyAsync(() -> {
                    if (distSq(sx, sy, sz, ax, ay, az) <= 1.5D
                            && canStepDirectlyInGrid(localGrid, sx, sy, sz, ax, ay, az)) {
                        return tailCopy;
                    }
                    List<GridPoint> patchPts = findGridPathBounded(
                            localGrid, sx, sy, sz, ax, ay, az,
                            safeDrop, allowBridge, LOCAL_PATCH_MAX_EXPANSIONS);
                    if (!patchPts.isEmpty()) {
                        GridPoint last = patchPts.get(patchPts.size() - 1);
                        boolean exactAnchor = last.x() == ax && last.y() == ay && last.z() == az;
                        if (exactAnchor || canStepDirectlyInGrid(localGrid, last.x(), last.y(), last.z(), ax, ay, az)) {
                            int tailStart = exactAnchor ? 1 : 0;
                            List<Vec3> merged = new ArrayList<>(patchPts.size() + Math.max(0, tailCopy.size() - tailStart));
                            for (GridPoint p : patchPts) {
                                merged.add(new Vec3(p.x() + 0.5D, p.y(), p.z() + 0.5D));
                            }
                            for (int k = tailStart; k < tailCopy.size(); k++) {
                                merged.add(tailCopy.get(k));
                            }
                            return merged;
                        }
                    }
                    // 局部窗口无解，返回空由调用方按需退化为全图重算
                    return List.of();
                }, EXECUTOR);
            }
        }
        return search(captureSnapshot(level, currentPos, finalGoal).withMotion(motion), currentPos, finalGoal, safeDrop, allowBridge);
    }

    /**
     * 动态追击尾部局部续接：当旧路径前方仍有效且新目标靠近旧终点时，仅采集旧终点附近的小窗口续接尾部，
     * 避免每轮追击都在主线程全量扫描 56×24×56 大快照。
     */
    public static CompletableFuture<List<Vec3>> appendGoalTailAsync(
            Level level, BlockPos currentPos, List<Vec3> oldWaypoints, int curIdx,
            BlockPos newGoal, int maxSafeDrop, boolean allowBridge
    ) {
        return appendGoalTailAsync(level, currentPos, oldWaypoints, curIdx, newGoal, maxSafeDrop, allowBridge, MovementProfile.NORMAL);
    }

    static CompletableFuture<List<Vec3>> appendGoalTailAsync(
            Level level, BlockPos currentPos, List<Vec3> oldWaypoints, int curIdx,
            BlockPos newGoal, int maxSafeDrop, boolean allowBridge, MovementProfile motion
    ) {
        int safeDrop = Math.max(1, maxSafeDrop);
        if (oldWaypoints != null && curIdx >= 0 && curIdx < oldWaypoints.size()) {
            int tailStartIdx = Math.max(curIdx, oldWaypoints.size() - 4);
            Vec3 anchorVec = oldWaypoints.get(tailStartIdx);
            BlockPos anchorPos = BlockPos.containing(anchorVec.x, anchorVec.y, anchorVec.z);
            if (anchorPos.distSqr(newGoal) <= 100.0D) {
                VoxelGrid tailGrid = captureSnapshot(level, anchorPos, newGoal, TAIL_APPEND_PAD_H, TAIL_APPEND_PAD_V).withMotion(motion);
                List<Vec3> prefixCopy = new ArrayList<>(oldWaypoints.subList(curIdx, tailStartIdx + 1));
                int ax = anchorPos.getX(), ay = anchorPos.getY(), az = anchorPos.getZ();
                int gx = newGoal.getX(), gy = newGoal.getY(), gz = newGoal.getZ();
                return CompletableFuture.supplyAsync(() -> {
                    if (distSq(ax, ay, az, gx, gy, gz) <= 1.5D) {
                        return prefixCopy;
                    }
                    List<GridPoint> tailPts = findGridPathBounded(
                            tailGrid, ax, ay, az, gx, gy, gz,
                            safeDrop, allowBridge, TAIL_APPEND_MAX_EXPANSIONS);
                    if (!tailPts.isEmpty()) {
                        GridPoint last = tailPts.get(tailPts.size() - 1);
                        if (distSq(last.x(), last.y(), last.z(), gx, gy, gz) <= 2.5D) {
                            List<Vec3> merged = new ArrayList<>(prefixCopy.size() + tailPts.size());
                            merged.addAll(prefixCopy);
                            for (GridPoint p : tailPts) {
                                merged.add(new Vec3(p.x() + 0.5D, p.y(), p.z() + 0.5D));
                            }
                            return merged;
                        }
                    }
                    return List.of();
                }, EXECUTOR);
            }
        }
        return search(captureSnapshot(level, currentPos, newGoal).withMotion(motion), currentPos, newGoal, safeDrop, allowBridge);
    }

    /**
     * 主线程超轻量前瞻路点健康校验：仅探测未来 {@code lookahead} 个路点涉及的少量方块，不构建快照。
     *
     * @return 第一个被阻塞/失效的路点下标；若前瞻段全部可通行返回 {@code -1}。
     */
    public static int findFirstBlockedWaypoint(
            Level level, BlockPos currentPos, List<Vec3> waypoints, int startIdx, int lookahead, int maxSafeDrop
    ) {
        return findFirstBlockedWaypoint(level, currentPos, waypoints, startIdx, lookahead, maxSafeDrop, false);
    }

    public static int findFirstBlockedWaypoint(
            Level level, BlockPos currentPos, List<Vec3> waypoints, int startIdx, int lookahead, int maxSafeDrop,
            boolean allowBridge
    ) {
        return findFirstBlockedWaypoint(level, currentPos, waypoints, startIdx, lookahead, maxSafeDrop, allowBridge, MovementProfile.NORMAL);
    }

    static int findFirstBlockedWaypoint(
            Level level, BlockPos currentPos, List<Vec3> waypoints, int startIdx, int lookahead, int maxSafeDrop,
            boolean allowBridge, MovementProfile motion
    ) {
        if (waypoints == null || startIdx < 0 || startIdx >= waypoints.size()) {
            return -1;
        }
        int end = Math.min(waypoints.size() - 1, startIdx + Math.max(1, lookahead) - 1);
        BlockPos prev = currentPos;
        int safeDrop = Math.max(1, maxSafeDrop);
        for (int i = startIdx; i <= end; i++) {
            Vec3 wp = waypoints.get(i);
            BlockPos next = BlockPos.containing(wp.x, wp.y, wp.z);
            if (next.equals(prev)) {
                continue;
            }
            if (!isStepTraversable(level, prev, next, safeDrop, allowBridge, motion)) {
                return i;
            }
            prev = next;
        }
        return -1;
    }

    /** 异步算路完成后，避免重置为 0 导致已走过头部的假人掉头倒退，自动对齐到最近的合理路点下标。 */
    public static int findResumeWaypointIndex(List<Vec3> waypoints, Vec3 playerPos) {
        if (waypoints == null || waypoints.isEmpty() || playerPos == null) {
            return 0;
        }
        int searchLimit = Math.min(waypoints.size(), 6);
        int bestIdx = 0;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (int i = 0; i < searchLimit; i++) {
            Vec3 wp = waypoints.get(i);
            double dSq = wp.distanceToSqr(playerPos);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    @FunctionalInterface
    interface Cells {
        byte get(int x, int y, int z);
    }

    // 同高直跳。净空按本次跳跃最高点加站姿高度计算。
    static boolean canJump(Cells cells, int x, int y, int z, int dx, int dz, int span, MovementProfile motion) {
        if (span < 2 || span > motion.maxSpan() || Math.abs(dx) + Math.abs(dz) != 1) return false;
        for (int i = 0; i <= span; i++) {
            int px = x + dx * i, pz = z + dz * i;
            byte below = cells.get(px, y - 1, pz);
            if (i == 0 || i == span) {
                if (below != CELL_SOLID) return false;
            } else if (below != CELL_OPEN && below != CELL_CLIMBABLE) {
                return false;
            }
            for (int h = 0; h < motion.clearance(); h++) {
                if (cells.get(px, y + h, pz) != CELL_OPEN) return false;
            }
        }
        return true;
    }

    private static boolean canRise(Cells cells, int x, int y, int z, int nx, int nz, int rise, MovementProfile motion) {
        if (rise > motion.maxRise() || blocked(cells.get(x, y + 2, z))) return false;
        // 普通台阶允许碰顶。高跳只认连续实心墙及足够的头部空间，禁止穿越栅栏或悬挑。
        if (rise == 1) return true;
        if (cells.get(x, y - 1, z) != CELL_SOLID) return false;
        for (int h = 0; h < rise; h++) if (cells.get(nx, y + h, nz) != CELL_SOLID) return false;
        for (int h = 0; h < motion.clearance(); h++) {
            if (cells.get(x, y + h, z) != CELL_OPEN || (h >= rise && cells.get(nx, y + h, nz) != CELL_OPEN)) return false;
        }
        return true;
    }

    static Cells liveCells(Level level) {
        return (x, y, z) -> {
            BlockPos pos = new BlockPos(x, y, z);
            return level.isLoaded(pos) ? classify(level, pos) : CELL_DANGER;
        };
    }

    private static boolean isStepTraversable(
            Level level, BlockPos from, BlockPos to, int maxSafeDrop, boolean allowBridge, MovementProfile motion
    ) {
        if (!level.isLoaded(from) || !level.isLoaded(to)) {
            return false;
        }
        byte feet = classify(level, to);
        byte head = classify(level, to.above());
        if ((blocked(feet) && !isGate(feet)) || !headClear(feet, head)) {
            return false;
        }
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();
        if (!allowsGateStep(classify(level, from), feet, dx, dy, dz)) return false;
        if (Math.abs(dx) > 1 || Math.abs(dz) > 1) {
            return dy == 0 && canJump(liveCells(level), from.getX(), from.getY(), from.getZ(),
                    Integer.signum(dx), Integer.signum(dz), Math.abs(dx) + Math.abs(dz), motion);
        }
        boolean isPillarStep = allowBridge && dx == 0 && dz == 0 && dy == 1;
        if (feet == CELL_WATER && head != CELL_OPEN) return false;
        if (feet != CELL_CLIMBABLE && feet != CELL_WATER) {
            byte below = classify(level, to.below());
            if (below != CELL_SOLID && below != CELL_CLIMBABLE) {
                boolean canBridgeHere = allowBridge && below == CELL_OPEN
                        && ((dy == 0 && Math.abs(dx) + Math.abs(dz) == 1) || isPillarStep);
                if (!canBridgeHere) {
                    return false;
                }
            }
        }
        if (dy > 1 && dx == 0 && dz == 0) return false;
        if (dy > 0 && classify(level, from) != CELL_CLIMBABLE && !isPillarStep && (dx != 0 || dz != 0)) {
            return Math.abs(dx) + Math.abs(dz) == 1 && canRise(liveCells(level), from.getX(),
                    from.getY(), from.getZ(), to.getX(), to.getZ(), dy, motion);
        }
        if (dy < -maxSafeDrop && feet != CELL_CLIMBABLE && !safeWaterLanding(liveCells(level), to.getX(), to.getY(), to.getZ())) {
            return false;
        }
        if (dy < 0) {
            // 校验下落柱体中段（含水平切入时的头顶格），防止中段被新方块或岩浆阻挡
            for (int y = from.getY() + 1; y > to.getY(); y--) {
                byte mid = classify(level, new BlockPos(to.getX(), y, to.getZ()));
                if (blocked(mid)) {
                    return false;
                }
            }
        }
        if (dy == 1 && (dx != 0 || dz != 0 || isPillarStep)) {
            byte aboveHead = classify(level, from.above(2));
            if (blocked(aboveHead)) {
                return false;
            }
        }
        // 对角移动仅允许同层且两侧正交格均已加载、无实心/危险格，禁止斜向上/斜向下切角
        if (Math.abs(dx) == 1 && Math.abs(dz) == 1) {
            if (dy != 0) {
                return false;
            }
            BlockPos sideA = from.offset(dx, 0, 0);
            BlockPos sideB = from.offset(0, 0, dz);
            if (!level.isLoaded(sideA) || !level.isLoaded(sideB)) {
                return false;
            }
            byte aFeet = classify(level, sideA);
            byte aHead = classify(level, sideA.above());
            byte bFeet = classify(level, sideB);
            byte bHead = classify(level, sideB.above());
            if (blocked(aFeet)
                    || blocked(aHead)
                    || blocked(bFeet)
                    || blocked(bHead)) {
                return false;
            }
        }
        return true;
    }

    private static int findRejoinAnchorIndex(Level level, List<Vec3> waypoints, int brokenIdx) {
        int start = Math.min(waypoints.size() - 1, brokenIdx + 3);
        int end = Math.min(waypoints.size() - 1, brokenIdx + 12);
        for (int j = start; j <= end; j++) {
            Vec3 cand = waypoints.get(j);
            BlockPos pos = BlockPos.containing(cand.x, cand.y, cand.z);
            if (!level.isLoaded(pos)) {
                continue;
            }
            byte feet = classify(level, pos);
            byte head = classify(level, pos.above());
            if ((feet == CELL_OPEN || feet == CELL_CLIMBABLE)
                    && (head == CELL_OPEN || head == CELL_CLIMBABLE)
                    && (feet == CELL_CLIMBABLE || classify(level, pos.below()) == CELL_SOLID)) {
                return j;
            }
        }
        return -1;
    }

    /** 主线程同步采集只读快照（仅读取已加载区块，避免触发同步区块加载）。 */
    public static VoxelGrid captureSnapshot(Level level, BlockPos start, BlockPos goal) {
        return captureSnapshot(level, start, goal, HORIZONTAL_PADDING, VERTICAL_PADDING);
    }

    /** 主线程同步采集指定 padding 的只读快照（支持小局部窗口修复）。 */
    public static VoxelGrid captureSnapshot(Level level, BlockPos start, BlockPos goal, int padH, int padV) {
        int rawMinX = Math.min(start.getX(), goal.getX()) - padH;
        int rawMaxX = Math.max(start.getX(), goal.getX()) + padH;
        int rawMinZ = Math.min(start.getZ(), goal.getZ()) - padH;
        int rawMaxZ = Math.max(start.getZ(), goal.getZ()) + padH;
        int rawMinY = Math.min(start.getY(), goal.getY()) - padV;
        // padV 是脚部可达的高度，最高落脚点还需要一格头部净空。
        int rawMaxY = Math.max(start.getY(), goal.getY()) + padV + 1;

        int minX = clampAxisMin(rawMinX, rawMaxX, start.getX(), goal.getX(), MAX_HORIZONTAL_SPAN);
        int maxX = Math.min(rawMaxX, minX + MAX_HORIZONTAL_SPAN - 1);
        int minZ = clampAxisMin(rawMinZ, rawMaxZ, start.getZ(), goal.getZ(), MAX_HORIZONTAL_SPAN);
        int maxZ = Math.min(rawMaxZ, minZ + MAX_HORIZONTAL_SPAN - 1);
        int rawMinYClamped = Math.max(level.getMinY(), rawMinY);
        // 建筑上限 getMaxY() 上方为天空空气：向上留出 2 格（脚在 getMaxY()+1、头在 getMaxY()+2），避免顶层站立时头顶被判出界 SOLID
        int maxAllowedY = level.getMaxY() + 2;
        int rawMaxYClamped = Math.min(maxAllowedY, rawMaxY);
        if (rawMaxYClamped < rawMinYClamped) {
            rawMinYClamped = Math.max(level.getMinY(), Math.min(maxAllowedY, start.getY()));
            rawMaxYClamped = rawMinYClamped;
        }
        int minY = clampAxisMin(rawMinYClamped, rawMaxYClamped,
                Math.max(rawMinYClamped, Math.min(rawMaxYClamped, start.getY())),
                Math.max(rawMinYClamped, Math.min(rawMaxYClamped, goal.getY())),
                MAX_VERTICAL_SPAN);
        int maxY = Math.min(rawMaxYClamped, minY + MAX_VERTICAL_SPAN - 1);

        int sizeX = Math.max(1, maxX - minX + 1);
        int sizeY = Math.max(1, maxY - minY + 1);
        int sizeZ = Math.max(1, maxZ - minZ + 1);
        byte[] cells = new byte[sizeX * sizeY * sizeZ];

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    cursor.set(x, y, z);
                    byte code = level.isLoaded(cursor) ? classify(level, cursor) : CELL_BARRIER;
                    int idx = ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
                    cells[idx] = code;
                }
            }
        }
        return new VoxelGrid(minX, minY, minZ, sizeX, sizeY, sizeZ, cells);
    }

    /** 当起终点跨度超过窗口上限时，以 {@code start} 为锚点向 {@code goal} 方向截取，确保 {@code start} 始终在快照内。 */
    private static int clampAxisMin(int rawMin, int rawMax, int start, int goal, int maxSpan) {
        if (rawMax - rawMin + 1 <= maxSpan) {
            return rawMin;
        }
        // 仅水平余量超限时均分裁剪，避免短距离绕行的起点后方突然只剩 4 格。
        if (maxSpan == MAX_HORIZONTAL_SPAN) {
            int spare = maxSpan - Math.abs(goal - start) - 1;
            if (spare >= 0) {
                return Math.min(start, goal) - spare / 2;
            }
        }
        int backPad = Math.min(4, maxSpan / 4);
        int min = goal >= start ? start - backPad : start - (maxSpan - 1 - backPad);
        min = Math.max(rawMin, min);
        min = Math.min(min, start);
        min = Math.max(min, start - maxSpan + 1);
        return min;
    }

    private static byte classify(Level level, BlockPos pos) {
        return classify(level, pos, level.getBlockState(pos));
    }

    static byte classify(Level level, BlockPos pos, BlockState state) {
        if (state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS)
                || state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA)) {
            return CELL_DANGER;
        }
        if (state.is(BlockTags.CLIMBABLE)) {
            return CELL_CLIMBABLE;
        }
        if (GatePassage.woodenDoor(state)) {
            if (state.getValue(net.minecraft.world.level.block.DoorBlock.HALF)
                    == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) return CELL_DOOR_HEAD;
            return GatePassage.hasUpperHalf(level, pos, state) ? gateAxis(state) : CELL_BARRIER;
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock
                && !state.getValue(net.minecraft.world.level.block.FenceGateBlock.OPEN)
                && !state.getValue(net.minecraft.world.level.block.FenceGateBlock.POWERED)) {
            return gateAxis(state);
        }
        var shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) {
            if (state.is(Blocks.WATER) && state.getFluidState().isSource()) return CELL_WATER;
            return CELL_OPEN;
        }
        return shape.max(net.minecraft.core.Direction.Axis.Y) > 1.0D ? CELL_BARRIER : CELL_SOLID;
    }

    /** 纯内存 3D A* 寻路，返回 {@link Vec3} 路点列表。 */
    public static List<Vec3> findPath(
            VoxelGrid grid, int sx, int sy, int sz, int gx, int gy, int gz, int maxSafeDrop, boolean allowBridge
    ) {
        List<GridPoint> pts = findGridPath(grid, sx, sy, sz, gx, gy, gz, maxSafeDrop, allowBridge);
        List<Vec3> out = new ArrayList<>(pts.size());
        for (GridPoint p : pts) {
            out.add(new Vec3(p.x() + 0.5D, p.y(), p.z() + 0.5D));
        }
        return out;
    }

    public static List<GridPoint> findGridPath(
            VoxelGrid grid, int sx, int sy, int sz, int gx, int gy, int gz, int maxSafeDrop
    ) {
        return findGridPath(grid, sx, sy, sz, gx, gy, gz, maxSafeDrop, false);
    }

    /** 纯内存 3D A* 寻路（零 MC 依赖），支持平走、上跳 1 格、安全下落、对角不卡角，以及可选低价值方块搭桥/垫脚。 */
    public static List<GridPoint> findGridPath(
            VoxelGrid grid, int sx, int sy, int sz, int gx, int gy, int gz, int maxSafeDrop, boolean allowBridge
    ) {
        int maxExpansions = com.angelavatar.mods.config.AvatarConfig.behavior.pathfindingMaxExpansions();
        return findGridPathBounded(grid, sx, sy, sz, gx, gy, gz, maxSafeDrop, allowBridge, maxExpansions);
    }

    /** 支持显式扩展上限的扁平数组 3D A* 核心实现（供全图规划与局部小窗口拼接共用）。 */
    public static List<GridPoint> findGridPathBounded(
            VoxelGrid grid, int sx, int sy, int sz, int gx, int gy, int gz,
            int maxSafeDrop, boolean allowBridge, int maxExpansions
    ) {
        // 离线网格 API 保留可选搭建能力。真实移动只在纯移动失败后传入带库存的扩展。
        TerrainSearch terrain = allowBridge ? new TerrainSearch(new byte[grid.totalCells()],
                TerrainSearch.MAX_EDITS, new Vec3(sx + 0.5, sy, sz + 0.5)) : null;
        return searchGrid(grid, sx, sy, sz, gx, gy, gz, maxSafeDrop, maxExpansions, terrain);
    }

    static List<GridPoint> searchGrid(VoxelGrid grid, int sx, int sy, int sz, int gx, int gy, int gz,
                                      int maxSafeDrop, int maxExpansions, TerrainSearch terrain) {
        if (!grid.inBounds(sx, sy, sz)) {
            return List.of();
        }
        SearchWorkspace ws = terrain == null ? WORKSPACE.get() : new SearchWorkspace(terrain);
        ws.reset(grid.totalCells());

        int startId = grid.indexOf(sx, sy, sz);
        ws.setG(startId, 0.0D, -1);
        if (terrain != null) terrain.seed(startId, heuristic(sx, sy, sz, gx, gy, gz));
        ws.heap.push(startId, (terrain == null ? HEURISTIC_WEIGHT : TerrainSearch.WEIGHT) * heuristic(sx, sy, sz, gx, gy, gz));

        int bestId = startId;
        double bestDistSq = distSq(sx, sy, sz, gx, gy, gz);
        int expansions = 0;

        while (!ws.heap.isEmpty() && expansions < maxExpansions) {
            int curId = ws.heap.pop();
            if (ws.isClosed(curId)) {
                continue;
            }
            ws.markClosed(curId);
            double curG = ws.getG(curId);
            int cx = grid.xOf(curId);
            int cy = grid.yOf(curId);
            int cz = grid.zOf(curId);
            expansions++;

            double dSq = distSq(cx, cy, cz, gx, gy, gz);
            // 搜索提前结束时，不把没有后续上岸路径的水面当成部分路径终点。
            byte current = grid.get(cx, cy, cz);
            boolean water = current == CELL_WATER;
            if (terrain == null && !water && !isGate(current) && dSq < bestDistSq) {
                bestDistSq = dSq;
                bestId = curId;
            }
            if ((terrain == null ? dSq <= 1.5D : dSq == 0) && (!isGate(current) || dSq == 0) && (!water || grid.get(gx, gy, gz) == CELL_WATER)) {
                if (terrain != null) terrain.complete = true;
                return reconstruct(grid, ws.parent, curId, startId);
            }

            // 1. 四方向移动（平走 / 上 1 格 / 下落 1..maxSafeDrop / 可选搭桥）
            for (int[] d : CARDINALS) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                tryStep(grid, ws, curId, cx, cy, cz, curG, nx, nz, 1.0D, maxSafeDrop, gx, gy, gz);
                if (terrain != null && (current == CELL_OPEN || current == CELL_SOLID)) {
                    Action dig = terrain.dig(grid, curId, nx, cy, nz);
                    if (dig != null) relax(grid, ws, curId, curG + terrain.cost(grid, nx, cy, nz),
                            nx, cy, nz, gx, gy, gz, dig);
                    if (terrain.canPlace(curId) && grid.get(nx, cy - 1, nz) == CELL_OPEN
                            && grid.get(nx, cy, nz) == CELL_OPEN && grid.get(nx, cy + 1, nz) == CELL_OPEN) {
                        relax(grid, ws, curId, curG + 6, nx, cy, nz, gx, gy, gz, Action.BRIDGE);
                    }
                }
            }

            // 1.2 梯子/藤蔓/脚手架垂直攀爬（上下各 1 格；下梯子代价低于跳落，优先沿梯子安全下台）
            if (grid.get(cx, cy, cz) == CELL_CLIMBABLE) {
                if (grid.inBounds(cx, cy + 1, cz)
                        && grid.isPassable(cx, cy + 1, cz) && grid.isPassable(cx, cy + 2, cz)) {
                    relax(grid, ws, curId, curG + 1.1D, cx, cy + 1, cz, gx, gy, gz);
                }
                if (grid.inBounds(cx, cy - 1, cz) && !isGate(grid.get(cx, cy - 1, cz)) && grid.isStandable(cx, cy - 1, cz)) {
                    relax(grid, ws, curId, curG + 0.9D, cx, cy - 1, cz, gx, gy, gz);
                }
            }

            // 1.5 允许垫脚时：可原地垂直垫高 1 格（高代价，仅在无法绕行/上台阶时使用）
            if (terrain != null && terrain.canPlace(curId) && grid.inBounds(cx, cy + 1, cz)
                    && grid.get(cx, cy, cz) == CELL_OPEN
                    && grid.get(cx, cy + 1, cz) == CELL_OPEN
                    && grid.get(cx, cy + 2, cz) == CELL_OPEN) {
                relax(grid, ws, curId, curG + 8, cx, cy + 1, cz, gx, gy, gz, Action.PILLAR);
            }

            // 2. 对角平走（要求两侧正交格均开放，防止斜角卡墙）
            if (isGate(current)) continue;
            for (int[] d : DIAGONALS) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (grid.inBounds(nx, cy, nz)
                        && grid.isPassable(cx + d[0], cy, cz)
                        && grid.isPassable(cx + d[0], cy + 1, cz)
                        && grid.isPassable(cx, cy, cz + d[1])
                        && grid.isPassable(cx, cy + 1, cz + d[1])
                        && !isGate(grid.get(nx, cy, nz)) && grid.isStandable(nx, cy, nz)) {
                    relax(grid, ws, curId, curG + 1.414D, nx, cy, nz, gx, gy, gz);
                }
            }
        }

        if (terrain != null) {
            bestId = terrain.partial(expansions >= maxExpansions || !grid.inBounds(gx, gy, gz));
        }
        if (bestId == startId) {
            return List.of();
        }
        return reconstruct(grid, ws.parent, bestId, startId);
    }

    /**
     * 纯内存局部拼接修复（零 MC 依赖，供离线单元测试与算法验证复用）。
     */
    public static List<GridPoint> repairGridPath(
            VoxelGrid grid, GridPoint curPos, List<GridPoint> oldPath, int brokenIdx,
            GridPoint finalGoal, int maxSafeDrop, boolean allowBridge
    ) {
        if (oldPath != null && brokenIdx >= 0 && brokenIdx < oldPath.size()) {
            int start = Math.min(oldPath.size() - 1, brokenIdx + 3);
            int end = Math.min(oldPath.size() - 1, brokenIdx + 12);
            int rejoinIdx = -1;
            for (int j = start; j <= end; j++) {
                GridPoint cand = oldPath.get(j);
                if (grid.inBounds(cand.x(), cand.y(), cand.z()) && grid.isStandable(cand.x(), cand.y(), cand.z())) {
                    rejoinIdx = j;
                    break;
                }
            }
            if (rejoinIdx >= 0) {
                GridPoint anchor = oldPath.get(rejoinIdx);
                if (distSq(curPos.x(), curPos.y(), curPos.z(), anchor.x(), anchor.y(), anchor.z()) <= 1.5D
                        && canStepDirectlyInGrid(grid, curPos.x(), curPos.y(), curPos.z(), anchor.x(), anchor.y(), anchor.z())) {
                    return new ArrayList<>(oldPath.subList(rejoinIdx, oldPath.size()));
                }
                List<GridPoint> patch = findGridPathBounded(
                        grid, curPos.x(), curPos.y(), curPos.z(),
                        anchor.x(), anchor.y(), anchor.z(),
                        maxSafeDrop, allowBridge, LOCAL_PATCH_MAX_EXPANSIONS);
                if (!patch.isEmpty()) {
                    GridPoint last = patch.get(patch.size() - 1);
                    boolean exactAnchor = last.x() == anchor.x() && last.y() == anchor.y() && last.z() == anchor.z();
                    if (exactAnchor || canStepDirectlyInGrid(grid, last.x(), last.y(), last.z(),
                            anchor.x(), anchor.y(), anchor.z())) {
                        int tailStart = exactAnchor ? rejoinIdx + 1 : rejoinIdx;
                        List<GridPoint> merged = new ArrayList<>(patch.size() + Math.max(0, oldPath.size() - tailStart));
                        merged.addAll(patch);
                        for (int k = tailStart; k < oldPath.size(); k++) {
                            merged.add(oldPath.get(k));
                        }
                        return merged;
                    }
                }
            }
        }
        return findGridPath(grid, curPos.x(), curPos.y(), curPos.z(),
                finalGoal.x(), finalGoal.y(), finalGoal.z(), maxSafeDrop, allowBridge);
    }

    /**
     * 纯内存追击尾部局部续接（零 MC 依赖，供离线单元测试复用）。
     */
    public static List<GridPoint> appendGridTail(
            VoxelGrid grid, List<GridPoint> oldPath, int curIdx, GridPoint newGoal, int maxSafeDrop, boolean allowBridge
    ) {
        if (oldPath == null || curIdx < 0 || curIdx >= oldPath.size()) {
            return List.of();
        }
        int tailStartIdx = Math.max(curIdx, oldPath.size() - 4);
        GridPoint anchor = oldPath.get(tailStartIdx);
        if (distSq(anchor.x(), anchor.y(), anchor.z(), newGoal.x(), newGoal.y(), newGoal.z()) <= 1.5D) {
            return new ArrayList<>(oldPath.subList(curIdx, tailStartIdx + 1));
        }
        List<GridPoint> tail = findGridPathBounded(
                grid, anchor.x(), anchor.y(), anchor.z(),
                newGoal.x(), newGoal.y(), newGoal.z(),
                maxSafeDrop, allowBridge, TAIL_APPEND_MAX_EXPANSIONS);
        if (tail.isEmpty()) {
            return List.of();
        }
        GridPoint last = tail.get(tail.size() - 1);
        if (distSq(last.x(), last.y(), last.z(), newGoal.x(), newGoal.y(), newGoal.z()) > 2.5D) {
            return List.of();
        }
        List<GridPoint> merged = new ArrayList<>((tailStartIdx - curIdx + 1) + tail.size());
        for (int k = curIdx; k <= tailStartIdx; k++) {
            merged.add(oldPath.get(k));
        }
        merged.addAll(tail);
        return merged;
    }

    // 超过干地安全落差时要求连续两格水源和水面净空。扫描范围不超过已有快照。
    private static boolean safeWaterLanding(Cells cells, int x, int y, int z) {
        return cells.get(x, y, z) == CELL_WATER && cells.get(x, y - 1, z) == CELL_WATER
                && cells.get(x, y + 1, z) == CELL_OPEN;
    }

    private static void tryStep(
            VoxelGrid grid, SearchWorkspace ws, int curId, int cx, int cy, int cz, double curG,
            int nx, int nz, double baseCost, int maxSafeDrop,
            int gx, int gy, int gz
    ) {
        // 平走
        byte from = grid.get(cx, cy, cz);
        if (grid.inBounds(nx, cy, nz) && grid.isStandable(nx, cy, nz)) {
            if (!allowsGateStep(from, grid.get(nx, cy, nz), nx - cx, 0, nz - cz)) return;
            relax(grid, ws, curId, curG + baseCost, nx, cy, nz, gx, gy, gz);
            return;
        }
        if (isGate(from)) return;
        for (int rise = 1; rise <= grid.motion.maxRise(); rise++) {
            if (!grid.isStandable(nx, cy + rise, nz) || isGate(grid.get(nx, cy + rise, nz))) continue;
            if (canRise(grid, cx, cy, cz, nx, nz, rise, grid.motion)) {
                relax(grid, ws, curId, curG + baseCost + .35D * rise, nx, cy + rise, nz, gx, gy, gz);
                return;
            }
        }
        // 安全下落 1..maxSafeDrop 格
        if (grid.isPassable(nx, cy, nz) && grid.isPassable(nx, cy + 1, nz)) {
            // 保留下落候选，同时允许直接到达对岸，避免把沟底当成唯一前进方向。
            int dx = nx - cx, dz = nz - cz;
            for (int span = 2; span <= grid.motion.maxSpan(); span++) {
                if (canJump(grid, cx, cy, cz, dx, dz, span, grid.motion)) {
                    relax(grid, ws, curId, curG + span + 0.8D, cx + span * dx, cy, cz + span * dz, gx, gy, gz);
                    break;
                }
            }
            for (int drop = 1; drop <= cy - grid.minY; drop++) {
                int ny = cy - drop;
                if (!grid.inBounds(nx, ny, nz)) {
                    break;
                }
                byte cell = grid.get(nx, ny, nz);
                if (cell == CELL_DANGER || isGate(cell)) {
                    break;
                }
                if (grid.isStandable(nx, ny, nz)) {
                    if (drop > maxSafeDrop && !safeWaterLanding(grid, nx, ny, nz)) break;
                    // 若当前已处于梯子/藤蔓上且脚下仍有梯子，禁止松手向侧方跳落 >=2 格，强制沿梯子爬到底
                    if (drop >= 2 && grid.get(cx, cy, cz) == CELL_CLIMBABLE
                            && grid.get(cx, cy - 1, cz) == CELL_CLIMBABLE) {
                        break;
                    }
                    double dropPenalty;
                    if (cell == CELL_WATER) {
                        dropPenalty = 1.0D + 0.5D * drop;
                    } else if (cell == CELL_CLIMBABLE) {
                        // 踏上梯子/藤蔓格（如从平台边缘下梯子）：低代价，优先引导走梯子下台
                        dropPenalty = 0.25D * drop;
                    } else if (drop <= 3) {
                        // 1~3 格无伤下落：代价高于沿梯子逐格下降，有梯子时优先乖乖下梯子
                        dropPenalty = 1.15D * drop;
                    } else {
                        // >=4 格会触发原版摔落伤害：施加重惩罚，避免直接跳下高台
                        dropPenalty = 1.15D * 3.0D + 5.0D * (drop - 3);
                    }
                    relax(grid, ws, curId, curG + baseCost + dropPenalty, nx, ny, nz, gx, gy, gz);
                    break;
                }
                if (blocked(cell)) {
                    break;
                }
            }
        }
    }

    private static void relax(
            VoxelGrid grid, SearchWorkspace ws, int fromId, double tentativeG,
            int nx, int ny, int nz, int gx, int gy, int gz
    ) {
        relax(grid, ws, fromId, tentativeG, nx, ny, nz, gx, gy, gz, Action.WALK);
    }

    private static void relax(VoxelGrid grid, SearchWorkspace ws, int fromId, double tentativeG,
                              int nx, int ny, int nz, int gx, int gy, int gz, Action action) {
        TerrainSearch terrain = ws.terrain;
        if (terrain != null && fromId == terrain.root && action == Action.WALK) {
            tentativeG += terrain.initialCorrection(grid, nx, ny, nz);
        }
        // 邻近仙人掌/岩浆/火等危险格时施加安全缓冲代价，优先保持 1 格安全距离绕行，避免拐角擦伤
        double dangerPenalty = (nx == gx && ny == gy && nz == gz) ? 0.0D : adjacentDangerPenalty(grid, nx, ny, nz);
        double adjG = tentativeG + dangerPenalty;
        int nId = grid.indexOf(nx, ny, nz);
        if (!ws.isClosed(nId) && adjG < ws.getG(nId) - 1.0E-6D) {
            ws.setG(nId, adjG, fromId);
            double h = heuristic(nx, ny, nz, gx, gy, gz);
            if (terrain != null) {
                terrain.link(fromId, nId, action);
                terrain.consider(nId, h);
            }
            double weight = terrain == null ? HEURISTIC_WEIGHT : TerrainSearch.WEIGHT;
            ws.heap.push(nId, adjG + weight * h);
        }
    }

    private static double adjacentDangerPenalty(VoxelGrid grid, int x, int y, int z) {
        if (grid.get(x + 1, y, z) == CELL_DANGER || grid.get(x - 1, y, z) == CELL_DANGER
                || grid.get(x, y, z + 1) == CELL_DANGER || grid.get(x, y, z - 1) == CELL_DANGER
                || grid.get(x + 1, y + 1, z) == CELL_DANGER || grid.get(x - 1, y + 1, z) == CELL_DANGER
                || grid.get(x, y + 1, z + 1) == CELL_DANGER || grid.get(x, y + 1, z - 1) == CELL_DANGER) {
            return 2.5D;
        }
        return 0.0D;
    }

    private static List<GridPoint> reconstruct(VoxelGrid grid, int[] parent, int endId, int startId) {
        List<GridPoint> path = new ArrayList<>();
        int cur = endId;
        while (cur != startId && cur >= 0) {
            path.add(new GridPoint(grid.xOf(cur), grid.yOf(cur), grid.zOf(cur)));
            cur = parent[cur];
        }
        Collections.reverse(path);
        return path;
    }

    /** 3D Octile 启发式：贴合八方向平走（正交 1.0 / 对角 1.414）与垂直高度差。 */
    private static double heuristic(int x, int y, int z, int gx, int gy, int gz) {
        int dx = Math.abs(x - gx);
        int dz = Math.abs(z - gz);
        int dmin = Math.min(dx, dz);
        int dmax = Math.max(dx, dz);
        return (dmax - dmin) + 1.414D * dmin + Math.abs(y - gy);
    }

    private static double distSq(int x, int y, int z, int gx, int gy, int gz) {
        double dx = x - gx;
        double dy = y - gy;
        double dz = z - gz;
        return dx * dx + dy * dy + dz * dz;
    }

    /** 校验局部拼接兜底末点到锚点的最后一步是否合法可直连（防止斜角穿墙或无支撑跨越）。 */
    public static boolean canStepDirectlyInGrid(VoxelGrid grid, int fx, int fy, int fz, int tx, int ty, int tz) {
        int dx = tx - fx;
        int dy = ty - fy;
        int dz = tz - fz;
        int absX = Math.abs(dx);
        int absZ = Math.abs(dz);
        if (absX > 1 || absZ > 1 || Math.abs(dy) > 1) {
            return false;
        }
        if (dx == 0 && dy == 0 && dz == 0) {
            return true;
        }
        if (!allowsGateStep(grid.get(fx, fy, fz), grid.get(tx, ty, tz), dx, dy, dz)) return false;
        if (!grid.inBounds(tx, ty, tz) || !grid.isStandable(tx, ty, tz)) {
            return false;
        }
        if (absX == 1 && absZ == 1) {
            // 对角步仅允许同层且两侧正交格脚/头均可通行
            return dy == 0
                    && grid.isPassable(fx + dx, fy, fz) && grid.isPassable(fx + dx, fy + 1, fz)
                    && grid.isPassable(fx, fy, fz + dz) && grid.isPassable(fx, fy + 1, fz + dz);
        }
        if (dy == 1) {
            return grid.motion.maxRise() >= 1 && grid.isPassable(fx, fy + 2, fz);
        }
        if (dy == -1 && (absX + absZ == 1)) {
            return grid.isPassable(tx, fy, tz) && grid.isPassable(tx, fy + 1, tz);
        }
        return true;
    }

    /**
     * 轻量动态 3D 混合增量绕障追踪器（供 follow / pickup_item / attack / kite 统一复用）。
     *
     * <p>直线无遮挡且通畅时零开销直走；遇墙体遮挡、高差显著或短时卡住时，在后台线程池异步算路；
     * 前进过程中前瞻检查前方路点是否受阻（局部拼接修复），且目标小幅移动时优先尾部局部续接而非全量重算。
     */
    public static final class PathFollower {
        private static final long REPLAN_INTERVAL_TICKS = 18L;
        private static final long LOOKAHEAD_INTERVAL_TICKS = 6L;
        private static final double TAIL_APPEND_MAX_GOAL_SHIFT_SQ = 49.0D; // 7 格内允许尾部续接

        private CompletableFuture<List<Vec3>> pendingFuture;
        private boolean pendingIsLocalPatch = false;
        private List<Vec3> waypoints = List.of();
        private int wpIdx = 0;
        private long nextPlanTick = 0L;
        private long nextLookaheadTick = 0L;
        private BlockPos lastGoalPos;
        private Vec3 lastCheckPos;
        private long lastCheckTick = 0L;
        private boolean stuck = false;
        private final Parkour parkour = new Parkour();
        private boolean awaitingJumpPath;
        private final HeightRetry heights = new HeightRetry();
        private final GatePassage gates = new GatePassage();

        public void stepTowards(com.angelavatar.mods.entity.AngelFakePlayer player,
                                Vec3 targetPos, boolean obstructed, boolean sprint, long gameTime) {
            // 若 LOCOMOTION 通道正在执行不可打断的保命/搭柱任务（pillar_up / bury_shelter / seal_entrance），
            // 其它通道（如 HAND 的 attack / frenzy_attack / use_item）禁止抢夺位移，避免把假人从柱子上推下去
            var capSet = player.getCapabilitySet();
            if (capSet != null) {
                for (var running : capSet.runtime().currentTasks()) {
                    var capOpt = capSet.registry().findById(running.capabilityId());
                    if (capOpt.isPresent()
                            && capOpt.get().channel() == com.angelavatar.mods.capability.CapabilityChannel.LOCOMOTION
                            && !capOpt.get().interruptible()) {
                        return;
                    }
                }
            }
            if (parkour.airborne(player) || gates.afterCrossing(player)) return;
            int maxDrop = Math.max(3, GameInteractionHelper.safeFallHeight(player)
                    + com.angelavatar.mods.config.AvatarConfig.behavior.maxDropBonus());
            BlockPos goal = BlockPos.containing(targetPos.x, targetPos.y, targetPos.z);
            if (parkour.waitingAtEdge()) {
                if (parkour.pauseAtEdge(player)) return;
                if (pendingFuture != null) pendingFuture.cancel(false);
                pendingIsLocalPatch = false;
                lastGoalPos = goal;
                waypoints = List.of();
                wpIdx = 0;
                awaitingJumpPath = true;
                pendingFuture = findPathAsync(player, goal, maxDrop, false, heights, true);
            }
            if (awaitingJumpPath && pendingFuture != null && !pendingFuture.isDone()) return;
            awaitingJumpPath = false;

            if (pendingFuture != null && pendingFuture.isDone()) {
                CompletableFuture<List<Vec3>> done = pendingFuture;
                boolean wasLocal = pendingIsLocalPatch;
                pendingFuture = null;
                pendingIsLocalPatch = false;
                try {
                    List<Vec3> computed = done.getNow(List.of());
                    if (computed != null && !computed.isEmpty()) {
                        this.waypoints = computed;
                        this.wpIdx = resumeIndex(computed, player);
                    } else if (wasLocal) {
                        // 局部拼接或尾部续接无解，立刻按需退化为全图重算（不跳过本 tick 移动）
                        pendingFuture = findPathAsync(player, goal, maxDrop, false, heights, true);
                    } else {
                        // 全图重算也无解，清空过期旧路点，防止反复围绕已阻断路径死循环
                        this.waypoints = List.of();
                        this.wpIdx = 0;
                    }
                } catch (RuntimeException ignored) {
                }
            }

            // 每 8 tick 检查一次是否被地形卡住（3D 位移 < 0.25 格，兼容垂直爬梯/上升）
            if (lastCheckPos == null) {
                lastCheckPos = player.position();
                lastCheckTick = gameTime;
            } else if (gameTime - lastCheckTick >= 8L) {
                double moved = player.position().distanceTo(lastCheckPos);
                stuck = moved < 0.25D;
                lastCheckPos = player.position();
                lastCheckTick = gameTime;
            }

            // 前瞻检查已有路径是否被动态障碍破坏（无需等到卡住才重算）
            if (pendingFuture == null && waypoints != null && wpIdx < waypoints.size() && gameTime >= nextLookaheadTick
                    && (player.onGround() || player.onClimbable() || player.isInWater())) {
                nextLookaheadTick = gameTime + LOOKAHEAD_INTERVAL_TICKS;
                int brokenIdx = findFirstBlockedWaypoint(player.level(), player.blockPosition(), waypoints, wpIdx, 6, maxDrop, false, MovementProfile.capture(player));
                if (brokenIdx >= 0) {
                    nextPlanTick = gameTime + REPLAN_INTERVAL_TICKS;
                    lastGoalPos = goal;
                    pendingIsLocalPatch = true;
                    pendingFuture = repairPathAsync(
                            player.level(), player.blockPosition(), waypoints, wpIdx, brokenIdx, goal, maxDrop, false, MovementProfile.capture(player));
                }
            }

            boolean needPath = obstructed || stuck || player.horizontalCollision
                    || (wpIdx < waypoints.size() && goal.equals(lastGoalPos))
                    || Math.abs(targetPos.y - player.getY()) > 1.2D;
            if (needPath && pendingFuture == null && gameTime >= nextPlanTick) {
                nextPlanTick = gameTime + REPLAN_INTERVAL_TICKS;
                double goalShiftSq = lastGoalPos != null ? goal.distSqr(lastGoalPos) : Double.POSITIVE_INFINITY;
                boolean hasValidWaypoints = waypoints != null && wpIdx < waypoints.size();
                // 目标未明显移动且当前前瞻路点仍通畅时不重复算路
                if (!stuck && hasValidWaypoints && goalShiftSq < 1.0D) {
                    // keep current waypoints
                } else {
                    boolean canTailAppend = !stuck && hasValidWaypoints
                            && goalShiftSq <= TAIL_APPEND_MAX_GOAL_SHIFT_SQ
                            && findFirstBlockedWaypoint(player.level(), player.blockPosition(), waypoints, wpIdx, 6, maxDrop, false, MovementProfile.capture(player)) < 0;
                    lastGoalPos = goal;
                    if (canTailAppend) {
                        pendingIsLocalPatch = true;
                        pendingFuture = appendGoalTailAsync(
                                player.level(), player.blockPosition(), waypoints, wpIdx, goal, maxDrop, false, MovementProfile.capture(player));
                    } else {
                        pendingIsLocalPatch = false;
                        pendingFuture = findPathAsync(player, goal, maxDrop, false, heights, stuck && goalShiftSq < 1.0D);
                    }
                }
            }

            Vec3 stepTarget = targetPos;
            if (needPath && waypoints != null && !waypoints.isEmpty()) {
                while (wpIdx < waypoints.size()) {
                    Vec3 wp = waypoints.get(wpIdx);
                    double hDist = Math.hypot(wp.x - player.getX(), wp.z - player.getZ());
                    double radius = beforeGap(waypoints, wpIdx) ? 0.15D : 0.35D;
                    if (reachedWaypoint(hDist, radius, wp.y - player.getY())) {
                        wpIdx++;
                    } else {
                        break;
                    }
                }
                if (wpIdx < waypoints.size()) {
                    stepTarget = waypoints.get(wpIdx);
                } else if (pendingFuture == null && goal.equals(lastGoalPos)
                        && waypoints.getLast().distanceToSqr(targetPos) > 4.0D) {
                    waypoints = List.of();
                    wpIdx = 0;
                    pendingIsLocalPatch = false;
                    pendingFuture = findPathAsync(player, goal, maxDrop, false, heights, true);
                }
            } else if (!needPath) {
                waypoints = List.of();
                wpIdx = 0;
                lastGoalPos = null;
            }

            if (gates.openAhead(player, stepTarget)) return;
            // 每 tick 显式复位潜行，避免经过一次崖边触发自动潜行后永久滞留在 0.08 速度
            player.setShiftKeyDown(false);
            boolean needDropDown = stepTarget.y < player.getY() - 0.5D;
            if (!parkour.approachJump(player, stepTarget)) {
                GameInteractionHelper.stepTowards(player, stepTarget, sprint, !needDropDown && player.onGround());
            }
        }

        public void cancel() {
            parkour.clear();
            awaitingJumpPath = false;
            heights.lastExpansion = null;
            gates.clear();
            if (pendingFuture != null && !pendingFuture.isDone()) {
                pendingFuture.cancel(true);
            }
            pendingFuture = null;
            pendingIsLocalPatch = false;
            waypoints = List.of();
            wpIdx = 0;
            lastGoalPos = null;
            lastCheckPos = null;
            lastCheckTick = 0L;
            stuck = false;
            nextPlanTick = 0L;
            nextLookaheadTick = 0L;
        }
    }
}
