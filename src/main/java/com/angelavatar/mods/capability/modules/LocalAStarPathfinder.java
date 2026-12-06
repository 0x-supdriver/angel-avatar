package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

/**
 * 局部 3D A* 寻路器：主线程采集只读体素快照，后台守护线程池异步计算路点，100% 线程安全且零主线程算路开销。
 */
public final class LocalAStarPathfinder {

    public static final byte CELL_OPEN = 0;
    public static final byte CELL_SOLID = 1;
    public static final byte CELL_DANGER = 2;
    public static final byte CELL_CLIMBABLE = 3;

    private static final int MAX_HORIZONTAL_SPAN = 56;
    private static final int MAX_VERTICAL_SPAN = 24;
    private static final int HORIZONTAL_PADDING = 8;
    private static final int VERTICAL_PADDING = 5;
    private static final int MAX_EXPANSIONS = 2500;

    private static final int[][] CARDINALS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] DIAGONALS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            r -> {
                Thread t = new Thread(r, "angelavatar-pathfinder");
                t.setDaemon(true);
                return t;
            }
    );

    private LocalAStarPathfinder() {
    }

    /** 纯 Java 网格坐标点，供离线单元测试与异步寻路内部使用。 */
    public record GridPoint(int x, int y, int z) {
    }

    /** 只读内存体素网格快照，可在后台线程安全访问。 */
    public static final class VoxelGrid {
        public final int minX, minY, minZ;
        public final int sizeX, sizeY, sizeZ;
        private final byte[] cells;

        public VoxelGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, byte[] cells) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.cells = cells;
        }

        public boolean inBounds(int x, int y, int z) {
            return x >= minX && x < minX + sizeX
                    && y >= minY && y < minY + sizeY
                    && z >= minZ && z < minZ + sizeZ;
        }

        public byte get(int x, int y, int z) {
            if (!inBounds(x, y, z)) {
                return CELL_SOLID;
            }
            int idx = ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
            return cells[idx];
        }

        public boolean isPassable(int x, int y, int z) {
            byte c = get(x, y, z);
            return c == CELL_OPEN || c == CELL_CLIMBABLE;
        }

        public boolean isStandable(int x, int y, int z) {
            byte feet = get(x, y, z);
            if (!isPassable(x, y + 1, z)) {
                return false;
            }
            if (feet == CELL_CLIMBABLE) {
                return true;
            }
            return feet == CELL_OPEN && get(x, y - 1, z) == CELL_SOLID;
        }
    }

    /**
     * 在 MC 主线程采集局部体素快照，随后在后台线程池异步执行 3D A* 寻路。
     */
    public static CompletableFuture<List<Vec3>> findPathAsync(
            Level level, BlockPos start, BlockPos goal, int maxSafeDrop, boolean allowBridge
    ) {
        VoxelGrid grid = captureSnapshot(level, start, goal);
        return CompletableFuture.supplyAsync(
                () -> findPath(grid, start.getX(), start.getY(), start.getZ(),
                        goal.getX(), goal.getY(), goal.getZ(), Math.max(1, maxSafeDrop), allowBridge),
                EXECUTOR
        );
    }

    /** 主线程同步采集只读快照（仅读取已加载区块，避免触发同步区块加载）。 */
    public static VoxelGrid captureSnapshot(Level level, BlockPos start, BlockPos goal) {
        int rawMinX = Math.min(start.getX(), goal.getX()) - HORIZONTAL_PADDING;
        int rawMaxX = Math.max(start.getX(), goal.getX()) + HORIZONTAL_PADDING;
        int rawMinZ = Math.min(start.getZ(), goal.getZ()) - HORIZONTAL_PADDING;
        int rawMaxZ = Math.max(start.getZ(), goal.getZ()) + HORIZONTAL_PADDING;
        int rawMinY = Math.min(start.getY(), goal.getY()) - VERTICAL_PADDING;
        int rawMaxY = Math.max(start.getY(), goal.getY()) + VERTICAL_PADDING;

        int midX = (start.getX() + goal.getX()) / 2;
        int midZ = (start.getZ() + goal.getZ()) / 2;
        int midY = (start.getY() + goal.getY()) / 2;

        int minX = Math.max(rawMinX, midX - MAX_HORIZONTAL_SPAN / 2);
        int maxX = Math.min(rawMaxX, minX + MAX_HORIZONTAL_SPAN - 1);
        int minZ = Math.max(rawMinZ, midZ - MAX_HORIZONTAL_SPAN / 2);
        int maxZ = Math.min(rawMaxZ, minZ + MAX_HORIZONTAL_SPAN - 1);
        int minY = Math.max(level.getMinY(), Math.max(rawMinY, midY - MAX_VERTICAL_SPAN / 2));
        int maxY = Math.min(level.getMaxY() - 1, Math.min(rawMaxY, minY + MAX_VERTICAL_SPAN - 1));

        int sizeX = Math.max(1, maxX - minX + 1);
        int sizeY = Math.max(1, maxY - minY + 1);
        int sizeZ = Math.max(1, maxZ - minZ + 1);
        byte[] cells = new byte[sizeX * sizeY * sizeZ];

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    cursor.set(x, y, z);
                    byte code;
                    if (!level.isLoaded(cursor)) {
                        code = CELL_SOLID;
                    } else {
                        code = classify(level, cursor);
                    }
                    int idx = ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
                    cells[idx] = code;
                }
            }
        }
        return new VoxelGrid(minX, minY, minZ, sizeX, sizeY, sizeZ, cells);
    }

    private static byte classify(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS)
                || state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA)) {
            return CELL_DANGER;
        }
        if (state.is(BlockTags.CLIMBABLE)) {
            return CELL_CLIMBABLE;
        }
        if (state.getCollisionShape(level, pos).isEmpty()) {
            return CELL_OPEN;
        }
        return CELL_SOLID;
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
        long startKey = pack(sx, sy, sz);
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        Map<Long, Double> gScore = new HashMap<>();
        Map<Long, Long> cameFrom = new HashMap<>();

        double initH = heuristic(sx, sy, sz, gx, gy, gz);
        open.add(new Node(sx, sy, sz, 0.0D, initH));
        gScore.put(startKey, 0.0D);

        long bestKey = startKey;
        double bestDistSq = distSq(sx, sy, sz, gx, gy, gz);

        int maxExpansions = com.angelavatar.mods.config.AvatarConfig.behavior.pathfindingMaxExpansions();
        int expansions = 0;
        while (!open.isEmpty() && expansions < maxExpansions) {
            Node cur = open.poll();
            long curKey = pack(cur.x, cur.y, cur.z);
            double curBestG = gScore.getOrDefault(curKey, Double.POSITIVE_INFINITY);
            if (cur.g > curBestG + 1e-6D) {
                continue;
            }
            expansions++;

            double dSq = distSq(cur.x, cur.y, cur.z, gx, gy, gz);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                bestKey = curKey;
            }
            if (dSq <= 1.5D) {
                return reconstruct(cameFrom, curKey, startKey);
            }

            // 1. 四方向移动（平走 / 上 1 格 / 下落 1..maxSafeDrop / 可选搭桥）
            for (int[] d : CARDINALS) {
                int nx = cur.x + d[0];
                int nz = cur.z + d[1];
                tryStep(grid, cur, curKey, nx, nz, 1.0D, maxSafeDrop, allowBridge, gx, gy, gz, open, gScore, cameFrom);
            }

            // 1.2 梯子/藤蔓/脚手架垂直攀爬（上下各 1 格；下梯子代价低于跳落，优先沿梯子安全下台）
            if (grid.get(cur.x, cur.y, cur.z) == CELL_CLIMBABLE) {
                if (grid.isPassable(cur.x, cur.y + 1, cur.z) && grid.isPassable(cur.x, cur.y + 2, cur.z)) {
                    relax(curKey, cur.g + 1.1D, cur.x, cur.y + 1, cur.z, gx, gy, gz, open, gScore, cameFrom);
                }
                if (grid.isStandable(cur.x, cur.y - 1, cur.z)) {
                    relax(curKey, cur.g + 0.9D, cur.x, cur.y - 1, cur.z, gx, gy, gz, open, gScore, cameFrom);
                }
            }

            // 1.5 允许垫脚时：可原地垂直垫高 1 格（高代价，仅在无法绕行/上台阶时使用）
            if (allowBridge && grid.get(cur.x, cur.y, cur.z) != CELL_CLIMBABLE
                    && grid.get(cur.x, cur.y + 1, cur.z) == CELL_OPEN
                    && grid.get(cur.x, cur.y + 2, cur.z) == CELL_OPEN) {
                relax(curKey, cur.g + 4.5D, cur.x, cur.y + 1, cur.z, gx, gy, gz, open, gScore, cameFrom);
            }

            // 2. 对角平走（要求两侧正交格均开放，防止斜角卡墙）
            for (int[] d : DIAGONALS) {
                int nx = cur.x + d[0];
                int nz = cur.z + d[1];
                if (grid.isPassable(cur.x + d[0], cur.y, cur.z)
                        && grid.isPassable(cur.x + d[0], cur.y + 1, cur.z)
                        && grid.isPassable(cur.x, cur.y, cur.z + d[1])
                        && grid.isPassable(cur.x, cur.y + 1, cur.z + d[1])
                        && grid.isStandable(nx, cur.y, nz)) {
                    relax(curKey, cur.g + 1.414D, nx, cur.y, nz, gx, gy, gz, open, gScore, cameFrom);
                }
            }
        }

        if (bestKey == startKey) {
            return List.of();
        }
        return reconstruct(cameFrom, bestKey, startKey);
    }

    private static void tryStep(
            VoxelGrid grid, Node cur, long curKey, int nx, int nz, double baseCost, int maxSafeDrop, boolean allowBridge,
            int gx, int gy, int gz,
            PriorityQueue<Node> open, Map<Long, Double> gScore, Map<Long, Long> cameFrom
    ) {
        // 平走
        if (grid.isStandable(nx, cur.y, nz)) {
            relax(curKey, cur.g + baseCost, nx, cur.y, nz, gx, gy, gz, open, gScore, cameFrom);
            return;
        }
        // 上跳 1 格
        if (grid.isPassable(cur.x, cur.y + 2, cur.z) && grid.isStandable(nx, cur.y + 1, nz)) {
            relax(curKey, cur.g + baseCost + 0.35D, nx, cur.y + 1, nz, gx, gy, gz, open, gScore, cameFrom);
            return;
        }
        // 安全下落 1..maxSafeDrop 格
        if (grid.isPassable(nx, cur.y, nz) && grid.isPassable(nx, cur.y + 1, nz)) {
            boolean foundDrop = false;
            for (int drop = 1; drop <= maxSafeDrop; drop++) {
                int ny = cur.y - drop;
                byte cell = grid.get(nx, ny, nz);
                if (cell == CELL_DANGER) {
                    break;
                }
                if (grid.isStandable(nx, ny, nz)) {
                    // 若当前已处于梯子/藤蔓上且脚下仍有梯子，禁止松手向侧方跳落 >=2 格，强制沿梯子爬到底
                    if (drop >= 2 && grid.get(cur.x, cur.y, cur.z) == CELL_CLIMBABLE
                            && grid.get(cur.x, cur.y - 1, cur.z) == CELL_CLIMBABLE) {
                        break;
                    }
                    double dropPenalty;
                    if (cell == CELL_CLIMBABLE) {
                        // 踏上梯子/藤蔓格（如从平台边缘下梯子）：低代价，优先引导走梯子下台
                        dropPenalty = 0.25D * drop;
                    } else if (drop <= 3) {
                        // 1~3 格无伤下落：代价高于沿梯子逐格下降，有梯子时优先乖乖下梯子
                        dropPenalty = 1.15D * drop;
                    } else {
                        // >=4 格会触发原版摔落伤害：施加重惩罚，避免直接跳下高台
                        dropPenalty = 1.15D * 3.0D + 5.0D * (drop - 3);
                    }
                    relax(curKey, cur.g + baseCost + dropPenalty, nx, ny, nz, gx, gy, gz, open, gScore, cameFrom);
                    foundDrop = true;
                    break;
                }
                if (cell == CELL_SOLID) {
                    break;
                }
            }
            // 允许搭桥且前方是沟壑/虚空（脚下为空气），允许垫 1 块低价值方块水平跨过（高代价，有路优先绕路）
            if (!foundDrop && allowBridge && grid.get(nx, cur.y - 1, nz) == CELL_OPEN) {
                relax(curKey, cur.g + baseCost + 4.0D, nx, cur.y, nz, gx, gy, gz, open, gScore, cameFrom);
            }
        }
    }

    private static void relax(
            long fromKey, double tentativeG, int nx, int ny, int nz, int gx, int gy, int gz,
            PriorityQueue<Node> open, Map<Long, Double> gScore, Map<Long, Long> cameFrom
    ) {
        long nKey = pack(nx, ny, nz);
        if (tentativeG < gScore.getOrDefault(nKey, Double.POSITIVE_INFINITY)) {
            gScore.put(nKey, tentativeG);
            cameFrom.put(nKey, fromKey);
            open.add(new Node(nx, ny, nz, tentativeG, tentativeG + heuristic(nx, ny, nz, gx, gy, gz)));
        }
    }

    private static List<GridPoint> reconstruct(Map<Long, Long> cameFrom, long endKey, long startKey) {
        List<GridPoint> path = new ArrayList<>();
        long cur = endKey;
        while (cur != startKey) {
            path.add(new GridPoint(unpackX(cur), unpackY(cur), unpackZ(cur)));
            Long prev = cameFrom.get(cur);
            if (prev == null) {
                break;
            }
            cur = prev;
        }
        Collections.reverse(path);
        return path;
    }

    private static double heuristic(int x, int y, int z, int gx, int gy, int gz) {
        return Math.abs(x - gx) + Math.abs(z - gz) + Math.abs(y - gy) * 1.2D;
    }

    private static double distSq(int x, int y, int z, int gx, int gy, int gz) {
        double dx = x - gx;
        double dy = y - gy;
        double dz = z - gz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFFL);
    }

    private static int unpackX(long key) {
        int v = (int) ((key >> 38) & 0x3FFFFFF);
        return (v & 0x2000000) != 0 ? (v | ~0x3FFFFFF) : v;
    }

    private static int unpackZ(long key) {
        int v = (int) ((key >> 12) & 0x3FFFFFF);
        return (v & 0x2000000) != 0 ? (v | ~0x3FFFFFF) : v;
    }

    private static int unpackY(long key) {
        int v = (int) (key & 0xFFFL);
        return (v & 0x800) != 0 ? (v | ~0xFFF) : v;
    }

    private record Node(int x, int y, int z, double g, double f) {
    }

    /**
     * 轻量动态 3D A* 绕障追踪器（供 follow / pickup_item / attack / kite 统一复用）。
     *
     * <p>直线无遮挡且通畅时零开销直走；一旦遇墙体遮挡、高差显著或短时卡住，自动在后台线程池异步算 3D A* 路径，
     * 沿路点绕墙/上下梯子/越障，并随移动目标定期重算。
     */
    public static final class PathFollower {
        private static final long REPLAN_INTERVAL_TICKS = 18L;

        private CompletableFuture<List<Vec3>> pendingFuture;
        private List<Vec3> waypoints = List.of();
        private int wpIdx = 0;
        private long nextPlanTick = 0L;
        private Vec3 lastCheckPos;
        private long lastCheckTick = 0L;
        private boolean stuck = false;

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
            if (pendingFuture != null && pendingFuture.isDone()) {
                try {
                    List<Vec3> computed = pendingFuture.getNow(List.of());
                    if (computed != null && !computed.isEmpty()) {
                        this.waypoints = computed;
                        this.wpIdx = 0;
                    }
                } catch (RuntimeException ignored) {
                } finally {
                    pendingFuture = null;
                }
            }

            // 每 8 tick 检查一次是否被地形卡住（水平移动 < 0.25 格）
            if (lastCheckPos == null) {
                lastCheckPos = player.position();
                lastCheckTick = gameTime;
            } else if (gameTime - lastCheckTick >= 8L) {
                double moved = Math.hypot(player.getX() - lastCheckPos.x, player.getZ() - lastCheckPos.z);
                stuck = moved < 0.25D;
                lastCheckPos = player.position();
                lastCheckTick = gameTime;
            }

            boolean needPath = obstructed || stuck || Math.abs(targetPos.y - player.getY()) > 1.2D;
            if (needPath && pendingFuture == null && gameTime >= nextPlanTick) {
                nextPlanTick = gameTime + REPLAN_INTERVAL_TICKS;
                int maxDrop = Math.max(3, GameInteractionHelper.safeFallHeight(player)
                        + com.angelavatar.mods.config.AvatarConfig.behavior.maxDropBonus());
                BlockPos goal = BlockPos.containing(targetPos.x, targetPos.y, targetPos.z);
                pendingFuture = findPathAsync(player.level(), player.blockPosition(), goal, maxDrop, false);
            }

            Vec3 stepTarget = targetPos;
            if (needPath && waypoints != null && !waypoints.isEmpty()) {
                while (wpIdx < waypoints.size()) {
                    Vec3 wp = waypoints.get(wpIdx);
                    double hDist = Math.hypot(wp.x - player.getX(), wp.z - player.getZ());
                    if (hDist <= 0.75D && Math.abs(wp.y - player.getY()) <= 1.2D) {
                        wpIdx++;
                    } else {
                        break;
                    }
                }
                if (wpIdx < waypoints.size()) {
                    stepTarget = waypoints.get(wpIdx);
                }
            } else if (!needPath) {
                waypoints = List.of();
                wpIdx = 0;
            }

            GameInteractionHelper.stepTowards(player, stepTarget, sprint);
        }

        public void cancel() {
            if (pendingFuture != null && !pendingFuture.isDone()) {
                pendingFuture.cancel(true);
            }
            pendingFuture = null;
            waypoints = List.of();
            wpIdx = 0;
        }
    }
}
