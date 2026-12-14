package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CompletedTask;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x1 移动与寻路子模块（Locomotion）。
 *
 * <p>v0.2 首批实现：{@code 0x10 move}、{@code 0x11 follow}、{@code 0x13 posture}；
 * {@code 0x12 wander} 与 {@code 0x14 flee} 码段预留至后续迭代。
 */
public final class LocomotionCapabilities {

    public static final int MOVE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x00);
    public static final int FOLLOW = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x01);
    public static final int WANDER = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x02);
    public static final int POSTURE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x03);
    public static final int FLEE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x04);
    public static final int SNEAK_MOVE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x05);
    public static final int JUMP = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x06);

    private static final double ARRIVAL_EPSILON = 0.35D;
    private static final double ARRIVAL_Y_TOLERANCE_GROUND = 0.45D;
    private static final double DEFAULT_FUZZY_TOLERANCE = 2.0D;
    private static final int MAX_STUCK_TICKS = 40;

    private LocomotionCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                MOVE,
                "move",
                "移动到目标坐标；默认 coord_mode=ground（按地面方块坐标自动检测顶面站立高度精准落脚，亦兼容传脚部空气坐标），可选 coord_mode=fuzzy 配合 tolerance 误差半径到达附近即可；支持步行/疾跑、自动跳跃越障与摔落伤害规避",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("y", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("z", ParamSchema.ParamType.FLOAT),
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "walk", "walk|sprint"),
                        ParamSchema.optional("coord_mode", ParamSchema.ParamType.ENUM, "ground", "ground|fuzzy"),
                        ParamSchema.optional("tolerance", ParamSchema.ParamType.FLOAT, DEFAULT_FUZZY_TOLERANCE, "0.5..16")
                ),
                new MoveHandler()
        ));

        registry.register(new Capability(
                FOLLOW,
                "follow",
                "持续跟随指定生物（含玩家），带默认安全间距范围且支持动态调整",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("target", ParamSchema.ParamType.STRING),
                        ParamSchema.optional("min_dist", ParamSchema.ParamType.FLOAT, 2.5D, "0.5..32"),
                        ParamSchema.optional("max_dist", ParamSchema.ParamType.FLOAT, 5.5D, "1..64"),
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "walk", "walk|sprint"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..72000")
                ),
                new FollowHandler()
        ));

        registry.register(new Capability(
                POSTURE,
                "posture",
                "原子身体姿态控制：站立(stand)、潜行(sneak)、跳跃(jump)",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("pose", ParamSchema.ParamType.ENUM, "stand|sneak|jump"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 20, "1..72000")
                ),
                new PostureHandler()
        ));

        registry.register(new Capability(
                WANDER,
                "wander",
                "在当前位置或指定锚点（如 home）周围巡回漫步；超出半径时自动返回",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("radius", ParamSchema.ParamType.FLOAT, 6.0D, "2..32"),
                        ParamSchema.optional("anchor", ParamSchema.ParamType.ENUM, "self", "self|home"),
                        ParamSchema.optional("center_x", ParamSchema.ParamType.FLOAT, null, "可选巡回中心 X"),
                        ParamSchema.optional("center_z", ParamSchema.ParamType.FLOAT, null, "可选巡回中心 Z"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, -1, "-1..72000")
                ),
                new WanderHandler()
        ));

        registry.register(new Capability(
                FLEE,
                "flee",
                "向远离最近威胁（或指定方向）的方向疾跑逃离",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("distance", ParamSchema.ParamType.FLOAT, 10.0D, "4..24")
                ),
                new FleeHandler()
        ));

        registry.register(new Capability(
                SNEAK_MOVE,
                "sneak_move",
                "全程潜行移动至目标坐标（贴边防掉落/潜伏靠近）；支持 coord_mode（ground 地面方块精准落脚 / fuzzy 模糊误差半径）",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("y", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("z", ParamSchema.ParamType.FLOAT),
                        ParamSchema.optional("coord_mode", ParamSchema.ParamType.ENUM, "ground", "ground|fuzzy"),
                        ParamSchema.optional("tolerance", ParamSchema.ParamType.FLOAT, DEFAULT_FUZZY_TOLERANCE, "0.5..16")
                ),
                new MoveHandler(true)
        ));

        registry.register(new Capability(
                JUMP,
                "jump",
                "跳跃原语：支持原地跳跃(vertical)、无视高度差强行往下跳(leap_down)与跑酷跳跃(parkour，自动计算边缘起跳点与助跑速度)",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "vertical", "vertical|leap_down|parkour"),
                        ParamSchema.optional("x", ParamSchema.ParamType.FLOAT, null, "目标 X（leap_down/parkour 必填）"),
                        ParamSchema.optional("y", ParamSchema.ParamType.FLOAT, null, "目标 Y（leap_down/parkour 必填）"),
                        ParamSchema.optional("z", ParamSchema.ParamType.FLOAT, null, "目标 Z（leap_down/parkour 必填）"),
                        ParamSchema.optional("sprint", ParamSchema.ParamType.BOOL, null, "是否疾跑起跳（parkour 模式不传则按距离与高度差自动判定）")
                ),
                new JumpHandler()
        ));
    }

    private static final java.util.Set<String> LOW_VALUE_BLOCK_IDS = java.util.Set.of(
            "minecraft:dirt", "minecraft:coarse_dirt", "minecraft:cobblestone",
            "minecraft:cobbled_deepslate", "minecraft:stone", "minecraft:deepslate",
            "minecraft:netherrack", "minecraft:andesite", "minecraft:diorite",
            "minecraft:granite", "minecraft:tuff", "minecraft:sandstone"
    );

    static boolean isLowValueBlockItem(net.minecraft.world.item.ItemStack stack) {
        if (!RealisticBlockHelper.isSolidBlockItem(stack)) {
            return false;
        }
        String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return LOW_VALUE_BLOCK_IDS.contains(id) || id.endsWith("_planks");
    }

    private static final class MoveHandler implements CapabilityHandler.ControlsLook {

        private static final String KEY_TARGET = "move_target";
        private static final String KEY_FUZZY = "move_fuzzy";
        private static final String KEY_TOLERANCE = "move_tolerance";
        private static final String KEY_SPRINT = "move_sprint";
        private static final String KEY_FORCE_SNEAK = "move_force_sneak";
        private static final String KEY_STUCK = "move_stuck_ticks";
        private static final String KEY_WAYPOINTS = "move_waypoints";
        private static final String KEY_WAYPOINT_IDX = "move_waypoint_idx";
        private static final String KEY_PATH_FUTURE = "move_path_future";
        private static final String KEY_PATH_IS_LOCAL = "move_path_is_local";
        private static final String KEY_NEXT_LOOKAHEAD = "move_next_lookahead";
        private static final String KEY_NEXT_REPAIR = "move_next_repair";
        private static final String KEY_REPLAN_COUNT = "move_replan_count";
        private static final String KEY_PARKOUR = "move_parkour";
        private static final String KEY_HEIGHTS = "move_height_retry";
        private static final String KEY_GATES = "move_gates";
        private static final String KEY_TERRAIN = "move_terrain";

        private final boolean defaultForceSneak;

        MoveHandler() {
            this(false);
        }

        MoveHandler(boolean defaultForceSneak) {
            this.defaultForceSneak = defaultForceSneak;
        }

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            double x = ((Number) args.get("x")).doubleValue();
            double y = ((Number) args.get("y")).doubleValue();
            double z = ((Number) args.get("z")).doubleValue();
            boolean forceSneak = defaultForceSneak;
            boolean sprint = !forceSneak && "sprint".equals(args.get("mode"));
            boolean fuzzy = "fuzzy".equals(args.get("coord_mode"));
            double tolerance = args.get("tolerance") instanceof Number num
                    ? Math.max(0.5D, Math.min(16.0D, num.doubleValue()))
                    : DEFAULT_FUZZY_TOLERANCE;
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                // P10：目标距离硬上限，避免一路寻路把远处区块全部加载/生成
                double horizontal = Math.hypot(x - player.getX(), z - player.getZ());
                double maxMove = com.angelavatar.mods.config.AvatarConfig.limits.moveMaxDistanceBlocks();
                if (horizontal > maxMove) {
                    return CapabilityResult.failed(String.format(
                            "目标距离超出上限（%.0f 格 > %.0f 格），请先分多段移动。", horizontal, maxMove));
                }
            }
            Vec3 target = (!fuzzy && player != null)
                    ? resolveGroundTarget(player.level(), x, y, z)
                    : new Vec3(x, y, z);
            var prevFuture = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
            if (prevFuture != null && !prevFuture.isDone()) {
                prevFuture.cancel(true);
            }
            task.clearFailure();
            task.putState(KEY_PARKOUR, new Parkour());
            task.putState(KEY_HEIGHTS, new LocalAStarPathfinder.HeightRetry());
            task.putState(KEY_GATES, new GatePassage());
            task.putState(KEY_TARGET, target);
            task.putState(KEY_FUZZY, fuzzy);
            task.putState(KEY_TOLERANCE, tolerance);
            task.putState(KEY_SPRINT, sprint);
            task.putState(KEY_FORCE_SNEAK, forceSneak);
            task.putState(KEY_STUCK, 0);
            task.putState(KEY_WAYPOINTS, null);
            task.putState(KEY_WAYPOINT_IDX, 0);
            task.putState(KEY_PATH_FUTURE, null);
            // 漫步、逃生等委托移动不能擅自拆墙。
            task.putState(KEY_TERRAIN, task.capabilityId() == MOVE || task.capabilityId() == SNEAK_MOVE
                    ? new TerrainFallback() : null);
            task.putState("last_x", null);
            task.putState("last_y", null);
            task.putState("last_z", null);
            task.putState("ladder_high_y", null);
            task.putState("ladder_low_y", null);
            task.putState("water_high_y", null);
            task.putState(KEY_REPLAN_COUNT, 0);
            task.putState(KEY_PATH_IS_LOCAL, Boolean.FALSE);
            task.putState(KEY_NEXT_LOOKAHEAD, ctx.gameTime() + 6L);
            task.putState(KEY_NEXT_REPAIR, 0L);

            if (player != null) {
                if (player.isSleeping()) {
                    player.stopSleepInBed(true, true);
                }
                if (forceSneak) {
                    player.setShiftKeyDown(true);
                }
                startAsyncPathfind(player, target, task, false);
            }
            String modeLabel = forceSneak ? "潜行" : (sprint ? "疾跑" : "步行");
            if (fuzzy) {
                return CapabilityResult.accepted(task.uuid(),
                        String.format("开始%s模糊移动至 (%.1f, %.1f, %.1f) 附近（容差 %.1f 格）。",
                                modeLabel, target.x, target.y, target.z, tolerance));
            }
            return CapabilityResult.accepted(task.uuid(),
                    String.format("开始%s移动至 (%.1f, %.1f, %.1f)。", modeLabel, target.x, target.y, target.z));
        }

        @SuppressWarnings("unchecked")
        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            Vec3 target = task.getState(KEY_TARGET, Vec3.class);
            if (player == null || target == null) {
                return true;
            }
            var parkour = task.getState(KEY_PARKOUR, Parkour.class);
            if (parkour.airborne(player)) return false;
            TerrainFallback terrain = task.getState(KEY_TERRAIN, TerrainFallback.class);
            if (parkour.waitingAtEdge()) {
                if (parkour.pauseAtEdge(player)) return false;
                var old = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
                if (old != null) old.cancel(false);
                task.putState(KEY_PATH_IS_LOCAL, false);
                task.putState(KEY_WAYPOINTS, null);
                if (terrain != null) terrain.resume();
                startAsyncPathfind(player, target, task, true);
                return false;
            }
            if (task.terrainStep()) return terrain.tick(ctx, task, task.getState(KEY_WAYPOINT_IDX, Integer.class));
            if (terrain != null && terrain.planning()) {
                var path = terrain.poll(ctx);
                if (path == null) return false;
                task.putState(KEY_WAYPOINTS, path);
                task.putState(KEY_WAYPOINT_IDX, 0);
                task.putState(KEY_STUCK, 0);
            }
            GatePassage gates = task.getState(KEY_GATES, GatePassage.class);
            if (gates != null && gates.afterCrossing(player)) return false;
            boolean fuzzy = Boolean.TRUE.equals(task.getState(KEY_FUZZY, Boolean.class));
            double tolerance = Optional.ofNullable(task.getState(KEY_TOLERANCE, Double.class))
                    .orElse(DEFAULT_FUZZY_TOLERANCE);
            if (isTargetReached(player.position(), target, fuzzy, tolerance)
                    && (gates == null || !gates.mustFinishCrossing(target))) {
                var pending = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
                if (pending != null && !pending.isDone()) {
                    pending.cancel(true);
                }
                task.putState(KEY_PATH_FUTURE, null);
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                return true;
            }

            // 自动识别坐船状态：复刻原版 AbstractBoat.controlBoat() 惯性转向、加速度、水阻与左右船桨物理
            // 状态兜底：校验船只存活且假人确实处于船的乘客/驾驶位
            if (player.isPassenger() && player.getVehicle() instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat boat) {
                if (!boat.isAlive() || !boat.hasPassenger(player)) {
                    player.stopRiding();
                    task.putState("boat_delta_rot", 0.0F);
                    return false;
                }
                double bdx = target.x - boat.getX();
                double bdz = target.z - boat.getZ();
                double bDist = Math.hypot(bdx, bdz);
                double boatHorizLimit = fuzzy ? Math.max(1.5D, tolerance) : 1.5D;
                double boatVertLimit = fuzzy ? Math.max(2.5D, tolerance) : 2.5D;
                if (bDist <= boatHorizLimit && Math.abs(target.y - boat.getY()) <= boatVertLimit) {
                    boat.setInput(false, false, false, false);
                    boat.setPaddleState(false, false);
                    task.putState("boat_delta_rot", 0.0F);
                    return true;
                }
                float targetYaw = (float) Math.toDegrees(Math.atan2(-bdx, bdz));
                float yawDiff = net.minecraft.util.Mth.degreesDifference(boat.getYRot(), targetYaw);
                boolean inputLeft = yawDiff < -8.0F;
                boolean inputRight = yawDiff > 8.0F;
                boolean inputUp = Math.abs(yawDiff) < 55.0F;

                float deltaRot = Optional.ofNullable(task.getState("boat_delta_rot", Float.class)).orElse(0.0F);
                deltaRot *= 0.9F;
                if (inputLeft) {
                    deltaRot -= 1.0F;
                }
                if (inputRight) {
                    deltaRot += 1.0F;
                }
                deltaRot = net.minecraft.util.Mth.clamp(deltaRot, -6.0F, 6.0F);
                task.putState("boat_delta_rot", deltaRot);

                float newYaw = boat.getYRot() + deltaRot;
                boat.setYRot(newYaw);
                GameInteractionHelper.smoothLookTowards(player, newYaw, 0.0F, 24.0F, 18.0F);

                float accel = 0.0F;
                if (inputRight != inputLeft && !inputUp) {
                    accel += 0.005F;
                }
                if (inputUp) {
                    accel += 0.04F;
                }
                float rad = newYaw * ((float) Math.PI / 180.0F);
                // 原版 AbstractBoat.tick() 在假人 isClientAuthoritative()==false 时已在服务端执行 floatBoat() 阻力与 move()，
                // 这里只施加与 AbstractBoat.controlBoat() 一致的转向与加速度，避免重复阻力与同 tick 双重 move。
                Vec3 nextVel = boat.getDeltaMovement().add(
                        net.minecraft.util.Mth.sin(-rad) * accel,
                        0.0D,
                        net.minecraft.util.Mth.cos(rad) * accel
                );
                boat.setInput(inputLeft, inputRight, inputUp, false);
                boat.setPaddleState((inputRight && !inputLeft) || inputUp, (inputLeft && !inputRight) || inputUp);
                boat.setDeltaMovement(nextVel);
                return false;
            }

            // 接收后台线程池异步计算完成的 A* 路点（局部拼接返回空时按需退化为全图重算）
            var future = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
            // 分段续路时守住实际落脚点。否则预移动会让脚底坐标进入下一格空气，
            // 新快照误以为已经跨过缺口，且重算可能错过增强规划冷却结束的时刻。
            if (terrain != null && terrain.resuming()) {
                player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
                if (future == null) {
                    if (parkour.waitForEffect(player)) return false;
                    if (terrain.ready(ctx, resolvePathfindGoal(player.level(), target))) {
                        startAsyncPathfind(player, target, task, true);
                    }
                    return false;
                }
                if (!future.isDone()) return false;
                terrain.resumed();
            }
            if (future != null && future.isDone()) {
                boolean wasLocal = Boolean.TRUE.equals(task.getState(KEY_PATH_IS_LOCAL, Boolean.class));
                task.putState(KEY_PATH_FUTURE, null);
                task.putState(KEY_PATH_IS_LOCAL, Boolean.FALSE);
                try {
                    List<Vec3> computed = (List<Vec3>) future.getNow(List.of());
                    if (terrain != null) terrain.discard();
                    if (computed != null && !computed.isEmpty()) {
                        task.putState(KEY_WAYPOINTS, computed);
                        task.putState(KEY_WAYPOINT_IDX,
                                LocalAStarPathfinder.resumeIndex(computed, player));
                    } else if (wasLocal) {
                        startAsyncPathfind(player, target, task, true);
                    } else {
                        task.putState(KEY_WAYPOINTS, null);
                        task.putState(KEY_WAYPOINT_IDX, 0);
                        if (terrain != null && player.onGround() && TerrainFallback.allowed(player)
                                && target.distanceToSqr(player.position()) > 1.5D) {
                            var goal = resolvePathfindGoal(player.level(), target);
                            if (parkour.waitForEffect(player)) {
                                terrain.resume();
                                return false;
                            }
                            if (terrain.ready(ctx, goal)) {
                                player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
                                terrain.begin(ctx, goal, maxDrop(player), buildingBlocks(player));
                                return false;
                            }
                            if (terrain.successfulCooldown()) {
                                terrain.resume();
                                return false;
                            }
                        }
                    }
                } catch (java.util.concurrent.CompletionException ignored) {
                }
            }

            // 选择当前路点（若异步算路尚未返回则先朝目标预移动）
            Vec3 stepTarget = target;
            List<Vec3> waypoints = task.getState(KEY_WAYPOINTS, List.class);
            if (waypoints != null && !waypoints.isEmpty()) {
                int idx = Optional.ofNullable(task.getState(KEY_WAYPOINT_IDX, Integer.class)).orElse(0);
                while (idx < waypoints.size()) {
                    if (terrain != null && terrain.needsAction(idx)) {
                        task.putState(KEY_WAYPOINT_IDX, idx);
                        return terrain.tick(ctx, task, idx);
                    }
                    Vec3 wp = waypoints.get(idx);
                    double wpDist = Math.hypot(wp.x - player.getX(), wp.z - player.getZ());
                    // 拐角路点（前后方向发生变化）收紧至 0.35 格才推进，避免提前切角擦碰仙人掌或卡墙角
                    double advanceRadius = 0.65D;
                    if (LocalAStarPathfinder.beforeGap(waypoints, idx)
                            || (terrain != null && idx + 1 == waypoints.size() && terrain.needsContinuation(wp, target))) {
                        advanceRadius = 0.15D;
                    } else if (idx + 1 < waypoints.size()) {
                        Vec3 nextWp = waypoints.get(idx + 1);
                        double prevDx = idx > 0 ? (wp.x - waypoints.get(idx - 1).x) : (wp.x - player.getX());
                        double prevDz = idx > 0 ? (wp.z - waypoints.get(idx - 1).z) : (wp.z - player.getZ());
                        double nextDx = nextWp.x - wp.x;
                        double nextDz = nextWp.z - wp.z;
                        double dot = prevDx * nextDx + prevDz * nextDz;
                        double mag = Math.hypot(prevDx, prevDz) * Math.hypot(nextDx, nextDz);
                        if (mag > 1.0e-4D && (dot / mag) < 0.85D) {
                            advanceRadius = 0.35D;
                        }
                    }
                    if (LocalAStarPathfinder.reachedWaypoint(wpDist, advanceRadius, wp.y - player.getY())) {
                        idx++;
                    } else {
                        break;
                    }
                }
                task.putState(KEY_WAYPOINT_IDX, idx);
                // 长路线只拿到了快照内的部分路径。用当前位置续算，避免直走到下一面墙才重算。
                if (idx == waypoints.size() && (player.onGround() || player.onClimbable())
                        && (terrain != null ? terrain.needsContinuation(waypoints.getLast(), target)
                                : waypoints.getLast().distanceToSqr(target) > 4.0D)
                        && task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class) == null) {
                    task.putState(KEY_WAYPOINTS, null);
                    startAsyncPathfind(player, target, task, true);
                    if (terrain != null && player.onGround()) {
                        terrain.resume();
                        player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
                        task.putState(KEY_STUCK, 0);
                        return false;
                    }
                }
                if (idx < waypoints.size()) {
                    stepTarget = waypoints.get(idx);
                    // 借鉴 D* 前瞻感知：每 6 tick 轻量校验未来 8 步，发现动态障碍时立刻局部窗口拼接修复
                    long nextLookahead = Optional.ofNullable(task.getState(KEY_NEXT_LOOKAHEAD, Long.class)).orElse(0L);
                    long nextRepair = Optional.ofNullable(task.getState(KEY_NEXT_REPAIR, Long.class)).orElse(0L);
                    if ((terrain == null || !terrain.following())
                            && task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class) == null
                            && (player.onGround() || player.onClimbable() || player.isInWater())
                            && ctx.gameTime() >= nextLookahead && ctx.gameTime() >= nextRepair) {
                        task.putState(KEY_NEXT_LOOKAHEAD, ctx.gameTime() + 6L);
                        var beh = com.angelavatar.mods.config.AvatarConfig.behavior;
                        int maxDrop = Math.max(3, GameInteractionHelper.safeFallHeight(player) + beh.maxDropBonus());
                        int brokenIdx = LocalAStarPathfinder.findFirstBlockedWaypoint(
                                player.level(), player.blockPosition(), waypoints, idx, 8, maxDrop, false, MovementProfile.capture(player));
                        if (brokenIdx >= 0) {
                            task.putState(KEY_NEXT_REPAIR, ctx.gameTime() + 16L);
                            var goalPos = resolvePathfindGoal(player.level(), target);
                            task.putState(KEY_PATH_IS_LOCAL, Boolean.TRUE);
                            task.putState(KEY_PATH_FUTURE, LocalAStarPathfinder.repairPathAsync(
                                    player.level(), player.blockPosition(), waypoints, idx, brokenIdx,
                                    goalPos, maxDrop, false, MovementProfile.capture(player)));
                        }
                    }
                }
            }

            if (gates != null && gates.openAhead(player, stepTarget)) return false;
            var behavior = com.angelavatar.mods.config.AvatarConfig.behavior;
            boolean forceSneak = Boolean.TRUE.equals(task.getState(KEY_FORCE_SNEAK, Boolean.class));
            boolean needDropDown = stepTarget.y < player.getY() - 0.5D;
            int maxSafeFall = Math.max(3, GameInteractionHelper.safeFallHeight(player) + behavior.maxDropBonus());
            // 全程潜行原语保持潜行；普通寻路仅在开启边缘自动潜行、无需跳下且靠近悬崖边缘时自动潜行防滑落
            boolean shouldSneak = forceSneak
                    || (behavior.edgeAutoSneak() && player.onGround() && !needDropDown && GameInteractionHelper.isNearDropOff(player, maxSafeFall));
            player.setShiftKeyDown(shouldSneak);

            boolean sprint = !shouldSneak && Boolean.TRUE.equals(task.getState(KEY_SPRINT, Boolean.class));
            // 有可靠落点时才解除自动潜行起跳，空中不再因脚下是深沟而减速。
            if (!forceSneak && parkour.approachJump(player, stepTarget)) {
                task.putState(KEY_STUCK, 0);
                return false;
            }
            boolean moved = GameInteractionHelper.stepTowards(player, stepTarget, sprint, !needDropDown && player.onGround());
            Double lastX = task.getState("last_x", Double.class);
            Double lastY = task.getState("last_y", Double.class);
            Double lastZ = task.getState("last_z", Double.class);
            Double lastGroundY = task.getState("last_ground_y", Double.class);
            double curX = player.getX();
            double curY = player.getY();
            double curZ = player.getZ();
            // 水面反复浮沉不能无限清零卡住计数；只认可相对本次入水的新高度。
            boolean verticalCounts = false;
            // 梯脚来回振荡不算进展，只有本次攀爬达到新的最高或最低位置才计数。
            if (player.onClimbable()) {
                Double high = task.getState("ladder_high_y", Double.class);
                Double low = task.getState("ladder_low_y", Double.class);
                if (high == null || curY > high + 0.02D) {
                    task.putState("ladder_high_y", curY);
                    verticalCounts = true;
                }
                if (low == null || curY < low - 0.02D) {
                    task.putState("ladder_low_y", curY);
                    verticalCounts = true;
                }
            } else {
                task.putState("ladder_high_y", null);
                task.putState("ladder_low_y", null);
            }
            if (player.isInWater()) {
                Double high = task.getState("water_high_y", Double.class);
                if (high == null || curY > high + 0.02D) {
                    task.putState("water_high_y", curY);
                    verticalCounts = true;
                }
            } else if (player.onGround()) {
                task.putState("water_high_y", null);
            }
            boolean onGround = player.onGround();
            boolean progressed = true;
            if (lastX != null && lastY != null && lastZ != null) {
                progressed = hasMoveProgressed(
                        curX - lastX, curY - lastY, curZ - lastZ,
                        verticalCounts, curY, lastGroundY, onGround);
            }
            if (onGround) {
                task.putState("last_ground_y", curY);
            }
            task.putState("last_x", curX);
            task.putState("last_y", curY);
            task.putState("last_z", curZ);
            if (!moved || !progressed) {
                int stuck = Optional.ofNullable(task.getState(KEY_STUCK, Integer.class)).orElse(0) + 1;
                task.putState(KEY_STUCK, stuck);
                int replans = Optional.ofNullable(task.getState(KEY_REPLAN_COUNT, Integer.class)).orElse(0);
                if (stuck == 12 && replans < 2 && task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class) == null) {
                    task.putState(KEY_REPLAN_COUNT, replans + 1);
                    startAsyncPathfind(player, target, task, true);
                }
                // 同一移动任务可能需要第二段搭桥。冷却只限制增强规划，普通重算照常进行。
                if (stuck >= MAX_STUCK_TICKS && terrain != null && TerrainFallback.allowed(player)
                        && terrain.waitingForRetry(ctx, resolvePathfindGoal(player.level(), target))) {
                    task.putState(KEY_STUCK, 0);
                    if (task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class) == null)
                        startAsyncPathfind(player, target, task, true);
                    return false;
                }
                if (stuck >= MAX_STUCK_TICKS) {
                    var pending = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
                    if (pending != null && !pending.isDone()) {
                        pending.cancel(true);
                    }
                    task.putState(KEY_PATH_FUTURE, null);
                    player.setSprinting(false);
                    player.setShiftKeyDown(false);
                    double remain = player.position().distanceTo(target);
                    task.markFailed(String.format(
                            "移动卡死（当前 %.1f,%.1f,%.1f，距目标 %.1f 格）",
                            player.getX(), player.getY(), player.getZ(), remain));
                    return true;
                }
            } else {
                task.putState(KEY_STUCK, 0);
                task.putState(KEY_REPLAN_COUNT, 0);
            }
            return false;
        }

        private static int buildingBlocks(AngelFakePlayer player) {
            int count = 0;
            for (int i = 0; i < 36; i++) {
                var stack = player.getInventory().getItem(i);
                if (isLowValueBlockItem(stack)) count += stack.getCount();
            }
            return count;
        }

        private static int maxDrop(AngelFakePlayer player) {
            return Math.max(3, GameInteractionHelper.safeFallHeight(player)
                    + com.angelavatar.mods.config.AvatarConfig.behavior.maxDropBonus());
        }

        private static void startAsyncPathfind(AngelFakePlayer player, Vec3 target, Task task, boolean retry) {
            int maxDrop = maxDrop(player);
            var terrain = task.getState(KEY_TERRAIN, TerrainFallback.class);
            if (terrain != null && terrain.following()) {
                terrain.discard();
                task.putState(KEY_WAYPOINTS, null);
            }
            var goal = resolvePathfindGoal(player.level(), target);
            task.putState(KEY_PATH_FUTURE,
                    LocalAStarPathfinder.findPathAsync(player, goal, maxDrop, false,
                            task.getState(KEY_HEIGHTS, LocalAStarPathfinder.HeightRetry.class), retry));
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            var terrain = task.getState(KEY_TERRAIN, TerrainFallback.class);
            if (terrain != null) terrain.cancel(ctx, task);
            var future = task.getState(KEY_PATH_FUTURE, java.util.concurrent.CompletableFuture.class);
            if (future != null) {
                future.cancel(false);
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                if (player.getVehicle() instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat ab) {
                    ab.setPaddleState(false, false);
                }
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                player.setDeltaMovement(Vec3.ZERO);
            }
        }
    }

    /**
     * 解析地面方块坐标对应的精确站立目标点：
     * <ul>
     *   <li>若 {@code (x,y,z)} 处存在碰撞箱（地面方块，如完整方块/半砖/农田/地毯），站立高度自动取方块碰撞箱顶面；整数 X/Z 自动居中到方块中心（+0.5）避免贴墙角卡死。</li>
     *   <li>若该格为空气但正下方 {@code y-1} 存在碰撞箱（兼容直接传脚部空气坐标），站立高度取下方方块顶面。</li>
     *   <li>若该格与下方均无碰撞箱（悬空或不可站立），保持原始坐标不向下吸附，防止不可达高空目标误判到达。</li>
     * </ul>
     */
    public static Vec3 resolveGroundTarget(net.minecraft.server.level.ServerLevel level, double x, double y, double z) {
        if (level == null) {
            return new Vec3(x, y, z);
        }
        net.minecraft.core.BlockPos blockPos = net.minecraft.core.BlockPos.containing(x, y, z);
        if (!level.isLoaded(blockPos)) {
            return new Vec3(x, y, z);
        }
        var shape = level.getBlockState(blockPos).getCollisionShape(level, blockPos);
        boolean hasBlock = !shape.isEmpty();
        double blockTop = hasBlock ? shape.max(net.minecraft.core.Direction.Axis.Y) : 0.0D;

        boolean hasBelow = false;
        double belowTop = 0.0D;
        if (!hasBlock) {
            net.minecraft.core.BlockPos belowPos = blockPos.below();
            if (level.isLoaded(belowPos)) {
                var belowShape = level.getBlockState(belowPos).getCollisionShape(level, belowPos);
                if (!belowShape.isEmpty()) {
                    hasBelow = true;
                    belowTop = belowShape.max(net.minecraft.core.Direction.Axis.Y);
                }
            }
        }
        double standY = computeStandY(blockPos.getY(), blockTop, hasBlock, belowTop, hasBelow, y);
        boolean grounded = hasBlock || hasBelow;
        double resolvedX = resolveGroundAxis(x, blockPos.getX(), grounded);
        double resolvedZ = resolveGroundAxis(z, blockPos.getZ(), grounded);
        return new Vec3(resolvedX, standY, resolvedZ);
    }

    /** 接地目标（无论传入地面方块坐标还是脚部空气坐标）整数 X/Z 自动居中到方块中心（+0.5），避免落在四角交界处卡墙角。 */
    public static double resolveGroundAxis(double coord, int blockCoord, boolean grounded) {
        return (grounded && coord == Math.floor(coord)) ? blockCoord + 0.5D : coord;
    }

    /**
     * 将精确站立目标点转换为 A* 可站立目标格：
     * 半砖（63.5）、农田（63.9375）、地毯（63.0625）等非完整方块顶面经 {@code BlockPos.containing}
     * 会落回该实心方块自身格（VoxelGrid 标记为 CELL_SOLID），若其上方格无碰撞箱则提升至 {@code raw.above()}，
     * 使 A* 目标格与脚下支撑格保持一致而不致断链。
     */
    public static net.minecraft.core.BlockPos resolvePathfindGoal(net.minecraft.world.level.Level level, Vec3 target) {
        net.minecraft.core.BlockPos raw = net.minecraft.core.BlockPos.containing(target.x, target.y, target.z);
        if (level == null || !level.isLoaded(raw)) {
            return raw;
        }
        var state = level.getBlockState(raw);
        boolean hasCollision = !state.getCollisionShape(level, raw).isEmpty();
        boolean climbable = state.is(net.minecraft.tags.BlockTags.CLIMBABLE);
        net.minecraft.core.BlockPos above = raw.above();
        boolean aboveEmpty = level.isLoaded(above) && level.getBlockState(above).getCollisionShape(level, above).isEmpty();
        int goalY = resolvePathfindGoalY(raw.getY(), hasCollision, climbable, aboveEmpty);
        return goalY == raw.getY() ? raw : above;
    }

    /** 纯数学 A* 目标格高度修正（供离线单测验证半砖/农田/地毯/完整方块/梯子等边界）。 */
    public static int resolvePathfindGoalY(int rawY, boolean hasBlockCollision, boolean isClimbable, boolean aboveEmpty) {
        if (hasBlockCollision && !isClimbable && aboveEmpty) {
            return rawY + 1;
        }
        return rawY;
    }

    /**
     * 移动进展判定（零 MC 依赖）：
     * 原地重力起跳/下落的垂直振荡（dy）不计作有效进展，避免封闭空腔下原地蹦迪反复清零 stuck 计数；
     * 仅水平位移、爬梯/游泳垂直位移，或落地后站立高度相对上次落地发生实质变化（>= 0.35 格）才计作进展。
     */
    public static boolean hasMoveProgressed(double dx, double dy, double dz,
                                            boolean verticalCounts, double curY,
                                            Double lastGroundY, boolean onGround) {
        if (dx * dx + dz * dz >= 0.0004D) {
            return true;
        }
        if (verticalCounts && dy * dy >= 0.0004D) {
            return true;
        }
        return onGround && lastGroundY != null && Math.abs(curY - lastGroundY) >= 0.35D;
    }

    /** 纯数学站立高度解析（供离线单测直接验证普通方块、半砖、脚部空气坐标与悬空坐标）。 */
    public static double computeStandY(int blockY, double blockTopOffset, boolean hasBlockCollision,
                                       double belowTopOffset, boolean hasBelowCollision, double rawY) {
        if (hasBlockCollision) {
            return blockY + blockTopOffset;
        }
        if (hasBelowCollision) {
            return (blockY - 1) + belowTopOffset;
        }
        return rawY;
    }

    /** 统一到达判定：ground 模式要求精准落脚，fuzzy 模式按 3D 球误差半径判定。 */
    public static boolean isTargetReached(Vec3 playerPos, Vec3 target, boolean fuzzy, double tolerance) {
        if (playerPos == null || target == null) {
            return false;
        }
        return isTargetReached(playerPos.x, playerPos.y, playerPos.z, target.x, target.y, target.z, fuzzy, tolerance);
    }

    /** 零 MC 依赖到达判定（供离线单测复用）。 */
    public static boolean isTargetReached(double px, double py, double pz,
                                          double tx, double ty, double tz,
                                          boolean fuzzy, double tolerance) {
        double dx = tx - px;
        double dy = ty - py;
        double dz = tz - pz;
        if (fuzzy) {
            double effectiveTol = Math.max(0.5D, tolerance);
            return (dx * dx + dy * dy + dz * dz) <= effectiveTol * effectiveTol;
        }
        double horizDist = Math.hypot(dx, dz);
        return horizDist <= ARRIVAL_EPSILON && Math.abs(dy) <= ARRIVAL_Y_TOLERANCE_GROUND;
    }

    static void pauseFollowForAttack(AvatarRuntimeContext ctx) {
        for (var task : ctx.capabilitySet().runtime().currentTasks()) {
            if (task.capabilityId() == FOLLOW) FollowHandler.pause(ctx, task);
        }
    }

    private static final class FollowHandler implements CapabilityHandler.ControlsLook {

        private static final String KEY_PAUSED_AT = "follow_paused_at";
        private static final String KEY_ATTACK_TICK = "follow_attack_tick";
        private static final String KEY_TARGET_UUID = "follow_target_uuid";
        private static final String KEY_TARGET_NAME = "follow_target";
        private static final String KEY_MIN_DIST = "follow_min_dist";
        private static final String KEY_MAX_DIST = "follow_max_dist";
        private static final String KEY_SPRINT = "follow_sprint";
        private static final String KEY_END_TICK = "follow_end_tick";
        private static final String KEY_CHASING = "follow_chasing";
        private static final String KEY_NEXT_CHECK = "follow_next_check";
        private static final String KEY_PATH_FOLLOWER = "follow_path_follower";
        private static final String KEY_MISSING_TICKS = "follow_missing_ticks";
        private static final String KEY_TARGET_IS_PLAYER = "follow_target_is_player";
        private static final String KEY_DURATION_EXPIRED = "follow_duration_expired";
        private static final long CHECK_INTERVAL_TICKS = 6L;
        /** 确认目标玩家离线或跨维度时的快速释放宽限（1 秒，防传送瞬间 1~2 tick 抖动）。 */
        private static final int FAST_MISSING_TICKS = 20;
        /** 普通实体脱离加载区块时的宽限（3 秒）。 */
        private static final int MAX_MISSING_TICKS = 60;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String target = args.get("target").toString();
            double minDist = ((Number) args.get("min_dist")).doubleValue();
            double maxDist = Math.max(minDist + 1.5D, ((Number) args.get("max_dist")).doubleValue());
            boolean sprint = "sprint".equals(args.get("mode"));
            int duration = ((Number) args.get("duration_ticks")).intValue();
            int maxTaskTicks = com.angelavatar.mods.config.AvatarConfig.limits.maxMovementTaskTicks();
            if (duration > maxTaskTicks) {
                duration = maxTaskTicks;
            }

            boolean isPlayerTarget = false;
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                // P10/P18：只解析 reach 内的目标；远处目标直接失败，不再"无限追"
                double maxFollow = com.angelavatar.mods.config.AvatarConfig.limits.followMaxDistanceBlocks();
                var resolved = GameInteractionHelper.findEntity(player, target, maxFollow);
                if (resolved.isEmpty()) {
                    return CapabilityResult.failed(String.format(
                            "跟随目标不存在、不在同维度或距离超出上限（%.0f 格）：%s", maxFollow, target));
                }
                task.putState(KEY_TARGET_UUID, resolved.get().getUUID());
                task.bindTarget(resolved.get().getUUID(), ctx.capabilitySet().runtime());
                var srv = player.level().getServer();
                if (srv != null && srv.getPlayerList().getPlayerByName(target) != null) {
                    isPlayerTarget = true;
                }
            }

            task.putState(KEY_TARGET_NAME, target);
            task.putState(KEY_MIN_DIST, minDist);
            task.putState(KEY_MAX_DIST, maxDist);
            task.putState(KEY_SPRINT, sprint);
            task.putState(KEY_END_TICK, duration > 0 ? ctx.gameTime() + duration : 0L);
            task.putState(KEY_CHASING, Boolean.FALSE);
            task.putState(KEY_NEXT_CHECK, ctx.gameTime());
            task.putState(KEY_PATH_FOLLOWER, new LocalAStarPathfinder.PathFollower());
            task.putState(KEY_MISSING_TICKS, 0);
            task.putState(KEY_TARGET_IS_PLAYER, isPlayerTarget);
            if (hasAttackTarget(ctx)) pause(ctx, task);
            return CapabilityResult.accepted(task.uuid(),
                    String.format("开始跟随 %s（迟滞区间 %.1f~%.1f 格）。", target, minDist, maxDist));
        }

        private static boolean hasAttackTarget(AvatarRuntimeContext ctx) {
            for (var other : ctx.capabilitySet().runtime().currentTasks()) {
                if (other.capabilityId() == InteractionCapabilities.ID_ATTACK && other.targetUuid() != null) return true;
            }
            return false;
        }

        private static void pause(AvatarRuntimeContext ctx, Task task) {
            task.putState(KEY_ATTACK_TICK, ctx.gameTime());
            if (task.state() == Task.State.SUSPEND) return;
            task.putState(KEY_PAUSED_AT, ctx.gameTime());
            task.setSuspended(true, ctx.capabilitySet().runtime());
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) follower.cancel();
            var player = ctx.fakePlayer();
            if (player != null && Boolean.TRUE.equals(task.getState(KEY_CHASING, Boolean.class))) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                if (player.getVehicle() instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat boat) {
                    boat.setPaddleState(false, false);
                }
            }
            task.putState(KEY_CHASING, false);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            if (hasAttackTarget(ctx)) {
                if (task.state() != Task.State.SUSPEND) pause(ctx, task);
                return false;
            }
            if (task.state() == Task.State.SUSPEND) {
                // 瞬时攻击或先于 follow 结束的攻击仍占用当前 tick。
                if (task.getState(KEY_ATTACK_TICK, Long.class) == ctx.gameTime()) return false;
                long paused = ctx.gameTime() - task.getState(KEY_PAUSED_AT, Long.class);
                long deadline = task.getState(KEY_END_TICK, Long.class);
                if (deadline > 0) task.putState(KEY_END_TICK, deadline + paused);
                task.putState(KEY_NEXT_CHECK, ctx.gameTime());
                task.setSuspended(false, ctx.capabilitySet().runtime());
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && endTick > 0L && ctx.gameTime() >= endTick) {
                task.putState(KEY_DURATION_EXPIRED, Boolean.TRUE);
                onCancel(ctx, task);
                return true;
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return false;
            }
            // 受击击退或浮空期间暂缓跟随牵引，尊重原版抛物线与击退物理，避免空中“无形拉回”
            if (player.hurtTime > 0 || (!player.onGround() && !player.isInWater() && !player.onClimbable())) {
                player.setSprinting(false);
                return false;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            // 跟随始终绑定启动时的实体，避免战斗后误跟同名生物或每 tick 遍历全维度。
            var id = task.getState(KEY_TARGET_UUID, java.util.UUID.class);
            Optional<Entity> targetOpt = id == null ? Optional.empty() : Optional.ofNullable(player.level().getEntity(id));
            task.bindTarget(targetOpt.map(Entity::getUUID).orElse(null), ctx.capabilitySet().runtime());
            if (targetOpt.isEmpty() || targetOpt.get().level() != player.level()) {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                task.putState(KEY_CHASING, Boolean.FALSE);
                var srv = player.level().getServer();
                var onlinePlayer = (srv != null && targetName != null)
                        ? srv.getPlayerList().getPlayerByName(targetName)
                        : null;
                boolean crossDimension = onlinePlayer != null && onlinePlayer.level() != player.level();
                boolean playerOffline = onlinePlayer == null
                        && Boolean.TRUE.equals(task.getState(KEY_TARGET_IS_PLAYER, Boolean.class));
                int missingLimit = (crossDimension || playerOffline) ? FAST_MISSING_TICKS : MAX_MISSING_TICKS;
                int missing = Optional.ofNullable(task.getState(KEY_MISSING_TICKS, Integer.class)).orElse(0) + 1;
                task.putState(KEY_MISSING_TICKS, missing);
                if (missing >= missingLimit) {
                    onCancel(ctx, task);
                    String reason = crossDimension
                            ? ("跟随目标已离开当前维度: " + targetName)
                            : (playerOffline ? ("跟随目标已离线: " + targetName)
                                             : ("跟随目标已离线或离开当前维度: " + targetName));
                    task.markFailed(reason);
                    return true;
                }
                return false;
            }
            if (targetOpt.get() instanceof net.minecraft.world.entity.player.Player) {
                task.putState(KEY_TARGET_IS_PLAYER, Boolean.TRUE);
            }
            task.putState(KEY_MISSING_TICKS, 0);
            Entity target = targetOpt.get();
            double dist = player.position().distanceTo(target.position());
            double maxDist = Optional.ofNullable(task.getState(KEY_MAX_DIST, Double.class)).orElse(5.5D);
            double minDist = Optional.ofNullable(task.getState(KEY_MIN_DIST, Double.class)).orElse(2.5D);
            boolean sprint = Boolean.TRUE.equals(task.getState(KEY_SPRINT, Boolean.class));

            boolean chasing = Boolean.TRUE.equals(task.getState(KEY_CHASING, Boolean.class));
            long nextCheck = Optional.ofNullable(task.getState(KEY_NEXT_CHECK, Long.class)).orElse(0L);
            if (ctx.gameTime() >= nextCheck) {
                if (!chasing && dist > maxDist) {
                    chasing = true;
                } else if (chasing && dist <= minDist) {
                    chasing = false;
                }
                task.putState(KEY_CHASING, chasing);
                task.putState(KEY_NEXT_CHECK, ctx.gameTime() + CHECK_INTERVAL_TICKS);
            }

            if (chasing) {
                var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
                if (follower == null) {
                    follower = new LocalAStarPathfinder.PathFollower();
                    task.putState(KEY_PATH_FOLLOWER, follower);
                }
                boolean obstructed = !player.hasLineOfSight(target);
                follower.stepTowards(player, target.position(), obstructed, sprint || dist > maxDist + 4.0D, ctx.gameTime());
            } else {
                player.setSprinting(false);
                player.setShiftKeyDown(false);
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            var follower = task.getState(KEY_PATH_FOLLOWER, LocalAStarPathfinder.PathFollower.class);
            if (follower != null) {
                follower.cancel();
            }
            if (task.state() == Task.State.SUSPEND) return;
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                if (player.getVehicle() instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat ab) {
                    ab.setPaddleState(false, false);
                }
                player.setSprinting(false);
                player.setShiftKeyDown(false);
                player.setDeltaMovement(Vec3.ZERO);
            }
        }

        @Override
        public boolean shouldNotifyOnFinish(Task task, CompletedTask completedTask) {
            return completedTask.outcome() == CompletedTask.Outcome.COMPLETED
                    && Boolean.TRUE.equals(task.getState(KEY_DURATION_EXPIRED, Boolean.class));
        }

        @Override
        public Map<String, Object> buildFinishEventData(AvatarRuntimeContext ctx, Task task, CompletedTask completedTask) {
            Map<String, Object> extra = new java.util.LinkedHashMap<>();
            String target = task.getState(KEY_TARGET_NAME, String.class);
            if (target != null && !target.isBlank()) {
                extra.put("target", target);
            }
            Object rawDuration = task.args().get("duration_ticks");
            if (rawDuration instanceof Number n && n.intValue() > 0) {
                extra.put("duration_ticks", n.intValue());
            }
            extra.put("finish_cause", "timeout");
            extra.put("text", target != null && !target.isBlank()
                    ? "跟随 " + target + " 的定时已到，已自动停止跟随，可自行决定是否继续跟随或切换其他行动。"
                    : "跟随定时已到，已自动停止跟随，可自行决定是否继续跟随或切换其他行动。");
            return extra;
        }
    }

    private static final class PostureHandler implements CapabilityHandler {

        private static final String KEY_POSE = "posture_pose";
        private static final String KEY_END_TICK = "posture_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String pose = args.get("pose").toString();
            int duration = ((Number) args.get("duration_ticks")).intValue();
            AngelFakePlayer player = ctx.fakePlayer();

            if ("stand".equals(pose)) {
                if (player != null) {
                    player.setShiftKeyDown(false);
                    player.setSprinting(false);
                }
                return CapabilityResult.success("已切换为站立姿态。");
            }
            if ("jump".equals(pose)) {
                if (player != null && player.onGround()) {
                    player.jumpFromGround();
                }
                return CapabilityResult.success("已执行跳跃。");
            }

            // sneak 持续姿态
            if (player != null) {
                player.setShiftKeyDown(true);
            }
            task.putState(KEY_POSE, pose);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            return CapabilityResult.accepted(task.uuid(), "开始保持潜行姿态 " + duration + " tick。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setShiftKeyDown(true);
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setShiftKeyDown(false);
            }
        }
    }

    private static final class WanderHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_RADIUS = "wander_radius";
        private static final String KEY_CENTER = "wander_center";
        private static final String KEY_USE_ANCHOR = "wander_use_anchor";
        private static final String KEY_END_TICK = "wander_end_tick";
        private static final String KEY_PAUSE_UNTIL = "wander_pause_until";
        private static final String KEY_RETURNING = "wander_returning";
        private static final String KEY_NEXT_BOUND_CHECK = "wander_next_bound_check";
        private final MoveHandler delegate = new MoveHandler();

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            double radius = args.get("radius") instanceof Number n ? Math.max(2.0D, n.doubleValue()) : 6.0D;
            String anchor = args.get("anchor") instanceof String s ? s.trim().toLowerCase() : "self";
            boolean hasCustomCenter = args.get("center_x") instanceof Number && args.get("center_z") instanceof Number;
            int rawDuration = args.get("duration_ticks") instanceof Number n ? n.intValue() : -1;

            double centerX = player.getX();
            double centerY = player.getY();
            double centerZ = player.getZ();
            boolean useAnchorBounds = false;

            if (hasCustomCenter) {
                centerX = ((Number) args.get("center_x")).doubleValue();
                centerZ = ((Number) args.get("center_z")).doubleValue();
                // P10：漫游中心同样受距离上限约束，否则半径外的"锚点"会把假人一路拖过去
                double centerDist = Math.hypot(centerX - player.getX(), centerZ - player.getZ());
                double maxCenter = com.angelavatar.mods.config.AvatarConfig.limits.wanderMaxCenterDistanceBlocks();
                if (centerDist > maxCenter) {
                    return CapabilityResult.failed(String.format(
                            "漫游中心距离超出上限（%.0f 格 > %.0f 格）：(%.1f, %.1f)",
                            centerDist, maxCenter, centerX, centerZ));
                }
                useAnchorBounds = true;
            } else if ("home".equals(anchor) && player.getHome() != null) {
                centerX = player.getHome().x;
                centerY = player.getHome().y;
                centerZ = player.getHome().z;
                useAnchorBounds = true;
            }

            // 锚点巡回默认持续 1200 tick（60秒，支持被打飞出界后多次自动归巢）；纯原地单次漫步默认 200 tick
            long endTick;
            if (rawDuration == 0) {
                endTick = 0L; // 无限持续巡回直到被打断
            } else if (rawDuration > 0) {
                endTick = ctx.gameTime() + Math.min(rawDuration,
                        com.angelavatar.mods.config.AvatarConfig.limits.maxMovementTaskTicks());
            } else {
                endTick = useAnchorBounds ? (ctx.gameTime() + 1200L) : (ctx.gameTime() + 200L);
            }

            Vec3 center = new Vec3(centerX, centerY, centerZ);
            task.putState(KEY_RADIUS, radius);
            task.putState(KEY_CENTER, center);
            task.putState(KEY_USE_ANCHOR, useAnchorBounds);
            task.putState(KEY_END_TICK, endTick);
            task.putState(KEY_PAUSE_UNTIL, 0L);
            task.putState(KEY_NEXT_BOUND_CHECK, ctx.gameTime() + 10L);

            return pickNextLeg(ctx, task, player, center, radius, useAnchorBounds);
        }

        private CapabilityResult pickNextLeg(AvatarRuntimeContext ctx, Task task, AngelFakePlayer player,
                                             Vec3 center, double radius, boolean useAnchorBounds) {
            double tx;
            double ty = player.getY();
            double tz;
            boolean returning = useAnchorBounds && Math.hypot(player.getX() - center.x, player.getZ() - center.z) > radius;
            if (returning) {
                tx = center.x;
                ty = center.y;
                tz = center.z;
            } else {
                double angle = player.getRandom().nextDouble() * Math.PI * 2.0D;
                double dist = 2.0D + player.getRandom().nextDouble() * Math.max(1.0D, radius - 2.0D);
                tx = center.x + Math.cos(angle) * dist;
                tz = center.z + Math.sin(angle) * dist;
            }
            task.putState(KEY_RETURNING, returning);
            Map<String, Object> moveArgs = Map.of("x", tx, "y", ty, "z", tz, "mode", "walk");
            return delegate.start(ctx, task, moveArgs);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && endTick > 0L && ctx.gameTime() >= endTick) {
                delegate.onCancel(ctx, task);
                return true;
            }

            // 落地检测：被击飞或浮空（非爬梯/非在水中）期间暂缓巡回与归巢推进，等落地后再走，避免诡异空中平移
            if (player.hurtTime > 0 || (!player.onGround() && !player.isInWater() && !player.onClimbable())) {
                return false;
            }

            Vec3 center = task.getState(KEY_CENTER, Vec3.class);
            double radius = Optional.ofNullable(task.getState(KEY_RADIUS, Double.class)).orElse(6.0D);
            boolean useAnchor = Boolean.TRUE.equals(task.getState(KEY_USE_ANCHOR, Boolean.class));

            // 锚点巡回期间每 10 tick 复检一次是否被打飞/漂移出半径：若出界且当前未在归巢，立即重新归巢
            long nextBoundCheck = Optional.ofNullable(task.getState(KEY_NEXT_BOUND_CHECK, Long.class)).orElse(0L);
            if (useAnchor && center != null && ctx.gameTime() >= nextBoundCheck) {
                task.putState(KEY_NEXT_BOUND_CHECK, ctx.gameTime() + 10L);
                boolean outside = Math.hypot(player.getX() - center.x, player.getZ() - center.z) > radius + 0.5D;
                boolean returning = Boolean.TRUE.equals(task.getState(KEY_RETURNING, Boolean.class));
                if (outside && !returning && player.hurtTime <= 0 && player.onGround()) {
                    task.putState(KEY_PAUSE_UNTIL, 0L);
                    pickNextLeg(ctx, task, player, center, radius, true);
                    return false;
                }
            }

            // 段间短暂停留（模拟真人巡回观望）
            long pauseUntil = Optional.ofNullable(task.getState(KEY_PAUSE_UNTIL, Long.class)).orElse(0L);
            if (pauseUntil > 0L) {
                if (ctx.gameTime() < pauseUntil) {
                    return false;
                }
                task.putState(KEY_PAUSE_UNTIL, 0L);
                if (center != null) {
                    pickNextLeg(ctx, task, player, center, radius, useAnchor);
                }
                return false;
            }

            boolean legDone = delegate.tick(ctx, task);
            if (!legDone) {
                return false;
            }
            // 随机漫步允许单段遇阻后换点或自然结束，清除委托 MoveHandler 的卡死失败标记
            task.clearFailure();
            // 单段到达：若未启用持续锚点（且未配置 duration=0），或已到时限，则结束；否则短暂停留后选下一段
            if (!useAnchor && (endTick == null || endTick > 0L)) {
                return true;
            }
            task.putState(KEY_RETURNING, Boolean.FALSE);
            long pauseTicks = 20L + player.getRandom().nextInt(25);
            task.putState(KEY_PAUSE_UNTIL, ctx.gameTime() + pauseTicks);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            delegate.onCancel(ctx, task);
        }
    }

    private static final class FleeHandler implements CapabilityHandler.ControlsLook {
        private final MoveHandler delegate = new MoveHandler();

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            double dist = args.get("distance") instanceof Number n ? n.doubleValue() : 10.0D;
            var threat = player.level().getEntitiesOfClass(
                    net.minecraft.world.entity.LivingEntity.class,
                    player.getBoundingBox().inflate(12.0D),
                    e -> e != player && e.isAlive()
            ).stream().min(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(player))).orElse(null);

            double dx;
            double dz;
            if (threat != null) {
                dx = player.getX() - threat.getX();
                dz = player.getZ() - threat.getZ();
                double len = Math.hypot(dx, dz);
                if (len < 0.01D) {
                    dx = 1.0D;
                    dz = 0.0D;
                } else {
                    dx /= len;
                    dz /= len;
                }
            } else {
                double angle = player.getRandom().nextDouble() * Math.PI * 2.0D;
                dx = Math.cos(angle);
                dz = Math.sin(angle);
            }
            Map<String, Object> moveArgs = Map.of(
                    "x", player.getX() + dx * dist,
                    "y", player.getY(),
                    "z", player.getZ() + dz * dist,
                    "mode", "sprint"
            );
            return delegate.start(ctx, task, moveArgs);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            return delegate.tick(ctx, task);
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            delegate.onCancel(ctx, task);
        }
    }

    /**
     * 跳跃原语处理器：
     * - vertical：原地跳跃
     * - leap_down：无视高度差强行向目标方向跃下（不检查掉落深度）
     * - parkour：跑酷跳跃（沿射线探测悬崖边缘，按水平距离与高度差自动选择走路/疾跑助跑并在最佳边缘距起跳）
     */
    private static final class JumpHandler implements CapabilityHandler.ControlsLook {

        private static final String KEY_PARKOUR = "jump_parkour";
        private static final String KEY_MODE = "jump_mode";
        private static final String KEY_TARGET = "jump_target";
        private static final String KEY_EDGE = "jump_edge";
        private static final String KEY_SPRINT = "jump_sprint";
        private static final String KEY_PHASE = "jump_phase";
        private static final String KEY_TICKS = "jump_ticks";
        private static final String KEY_AIRBORNE_START = "jump_airborne_start";
        private static final int MAX_JUMP_TICKS = 100;

        private enum Phase { APPROACH, AIRBORNE }

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String mode = String.valueOf(args.getOrDefault("mode", "vertical")).trim().toLowerCase();
            if ("vertical".equals(mode)) {
                if (player.onGround()) {
                    player.jumpFromGround();
                }
                return CapabilityResult.success("已执行原地跳跃。");
            }
            if (!"leap_down".equals(mode) && !"parkour".equals(mode)) {
                return CapabilityResult.failed("不支持的跳跃模式：" + mode);
            }
            if (args.get("x") == null || args.get("y") == null || args.get("z") == null) {
                return CapabilityResult.failed(mode + " 模式必须提供目标坐标 x, y, z。");
            }
            double tx = ((Number) args.get("x")).doubleValue();
            double ty = ((Number) args.get("y")).doubleValue();
            double tz = ((Number) args.get("z")).doubleValue();
            Vec3 target = new Vec3(tx, ty, tz);
            Vec3 start = player.position();
            Vec3 edge = findCliffEdge(player, start, target);
            double jumpSpan = Math.hypot(tx - edge.x, tz - edge.z);
            double dy = ty - start.y;

            boolean sprint = args.get("sprint") instanceof Boolean b
                    ? b
                    : !MovementProfile.capture(player).reaches(jumpSpan, dy, false);
            if ("parkour".equals(mode)) task.putState(KEY_PARKOUR, new Parkour());

            task.putState(KEY_MODE, mode);
            task.putState(KEY_TARGET, target);
            task.putState(KEY_EDGE, edge);
            task.putState(KEY_SPRINT, sprint);
            task.putState(KEY_PHASE, Phase.APPROACH);
            task.putState(KEY_TICKS, 0);
            task.putState(KEY_AIRBORNE_START, -1);
            player.setShiftKeyDown(false);
            return CapabilityResult.accepted(task.uuid(), "开始执行 " + mode + " 跳跃，目标 ("
                    + String.format("%.1f, %.1f, %.1f", tx, ty, tz) + ")，疾跑=" + sprint);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return true;
            }
            var parkour = task.getState(KEY_PARKOUR, Parkour.class);
            Integer prevTicks = task.getState(KEY_TICKS, Integer.class);
            int ticks = (prevTicks != null ? prevTicks : 0) + 1;
            task.putState(KEY_TICKS, ticks);
            if (ticks > MAX_JUMP_TICKS) {
                stopMotion(player);
                Phase timeoutPhase = task.getState(KEY_PHASE, Phase.class);
                task.markFailed(String.format(
                        "跳跃超时（阶段=%s，当前 %.1f,%.1f,%.1f）",
                        timeoutPhase != null ? timeoutPhase : Phase.APPROACH,
                        player.getX(), player.getY(), player.getZ()));
                return true;
            }

            Vec3 targetVal = task.getState(KEY_TARGET, Vec3.class);
            Vec3 target = targetVal != null ? targetVal : player.position();
            Vec3 edgeVal = task.getState(KEY_EDGE, Vec3.class);
            Vec3 edge = edgeVal != null ? edgeVal : target;
            boolean sprint = Boolean.TRUE.equals(task.getState(KEY_SPRINT, Boolean.class));
            Phase phaseVal = task.getState(KEY_PHASE, Phase.class);
            Phase phase = phaseVal != null ? phaseVal : Phase.APPROACH;

            Vec3 pos = player.position();
            faceTarget(player, target);
            if (parkour != null && phase == Phase.AIRBORNE) {
                if (parkour.airborne(player) || !player.onGround()) return false;
                stopMotion(player);
                if (pos.distanceTo(target) > .85) task.markFailed("跑酷跳跃未落在目标附近");
                return true;
            }
            if (parkour != null && player.onGround()) {
                if (pos.distanceTo(target) <= .75) {
                    stopMotion(player);
                    return true;
                }
                double edgeDistance = Math.hypot(edge.x - pos.x, edge.z - pos.z);
                if (edgeDistance <= .05 || isBlockAheadAir(player, target)) {
                    if (parkour.waitForEffect(player)) {
                        task.putState(KEY_TICKS, ticks - 1);
                        return false;
                    }
                    var motion = MovementProfile.atTakeoff(player);
                    if (!(task.args().get("sprint") instanceof Boolean)) {
                        sprint = !motion.reaches(Math.hypot(target.x - pos.x, target.z - pos.z), target.y - pos.y, false);
                    }
                    Vec3 takeoff = Parkour.refineApproach(pos, target, motion, sprint);
                    if (!takeoff.equals(pos) && player.getOnPos().above().equals(player.blockPosition())) {
                        GameInteractionHelper.stepTowards(player, takeoff, false);
                        return false;
                    }
                    if (!Parkour.clearArc(player, target, motion, sprint)) {
                        stopMotion(player);
                        task.markFailed("跑酷跳跃超出当前能力、路径受阻或落点缺少支撑");
                        return true;
                    }
                    parkour.launch(player, target, motion, sprint);
                    task.putState(KEY_PHASE, Phase.AIRBORNE);
                    return false;
                }
                if (target.y > pos.y + .5 && parkour.waitForEffect(player)) {
                    task.putState(KEY_TICKS, ticks - 1);
                    return false;
                }
                GameInteractionHelper.stepTowards(player, edge, sprint, false);
                if (!player.onGround()) task.putState(KEY_PHASE, Phase.AIRBORNE);
                return false;
            }
            GameInteractionHelper.stepTowards(player, target, sprint, false);

            if (phase == Phase.APPROACH) {
                if (edge.distanceToSqr(target) < 0.01D && pos.distanceTo(target) <= 0.75D && player.onGround()) {
                    stopMotion(player);
                    return true;
                }
                double distToEdge = Math.hypot(edge.x - pos.x, edge.z - pos.z);
                double takeoffThreshold = sprint ? 0.25D : 0.20D;
                boolean blockAheadAir = isBlockAheadAir(player, target);
                if (player.onGround() && (distToEdge <= takeoffThreshold || blockAheadAir)) {
                    faceTarget(player, target);
                    player.setSprinting(sprint);
                    player.jumpFromGround();
                    player.setOnGround(false);
                    task.putState(KEY_PHASE, Phase.AIRBORNE);
                    task.putState(KEY_AIRBORNE_START, ticks);
                } else if (!player.onGround()) {
                    // 已经走下悬崖边缘，自动转入空中阶段
                    task.putState(KEY_PHASE, Phase.AIRBORNE);
                    task.putState(KEY_AIRBORNE_START, ticks);
                }
                return false;
            }

            // AIRBORNE：落地或抵达目标附近即结束
            Integer airborneStartVal = task.getState(KEY_AIRBORNE_START, Integer.class);
            int airborneTicks = ticks - (airborneStartVal != null && airborneStartVal >= 0 ? airborneStartVal : ticks);
            double distToTarget = pos.distanceTo(target);
            if (distToTarget <= 0.85D && player.onGround()) {
                stopMotion(player);
                return true;
            }
            if (airborneTicks >= 3 && player.onGround()) {
                stopMotion(player);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                stopMotion(player);
            }
        }

        private static Vec3 findCliffEdge(AngelFakePlayer player, Vec3 start, Vec3 target) {
            double dx = target.x - start.x;
            double dz = target.z - start.z;
            double len = Math.hypot(dx, dz);
            if (len < 1.0E-4D) {
                return start;
            }
            double ux = dx / len;
            double uz = dz / len;
            var level = player.level();
            Vec3 lastSolid = start;
            int steps = (int) Math.ceil(len / 0.2D);
            for (int i = 1; i <= steps; i++) {
                double d = Math.min(len, i * 0.2D);
                double sx = start.x + ux * d;
                double sz = start.z + uz * d;
                var below = net.minecraft.core.BlockPos.containing(sx, start.y - 0.5D, sz);
                if (level.getBlockState(below).getCollisionShape(level, below).isEmpty()) {
                    return lastSolid;
                }
                lastSolid = new Vec3(sx, start.y, sz);
            }
            return target;
        }

        private static boolean isBlockAheadAir(AngelFakePlayer player, Vec3 target) {
            Vec3 pos = player.position();
            double dx = target.x - pos.x;
            double dz = target.z - pos.z;
            double len = Math.hypot(dx, dz);
            if (len < 1.0E-4D) {
                return false;
            }
            var level = player.level();
            var ahead = net.minecraft.core.BlockPos.containing(
                    pos.x + (dx / len) * 0.25D, pos.y - 0.5D, pos.z + (dz / len) * 0.25D);
            return level.getBlockState(ahead).getCollisionShape(level, ahead).isEmpty();
        }

        private static void faceTarget(AngelFakePlayer player, Vec3 target) {
            double dx = target.x - player.getX();
            double dz = target.z - player.getZ();
            float yaw = (float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
            player.setYRot(yaw);
            player.setYHeadRot(yaw);
        }

        private static void stopMotion(AngelFakePlayer player) {
            player.zza = 0.0F;
            player.xxa = 0.0F;
            player.setSprinting(false);
            Vec3 cur = player.getDeltaMovement();
            player.setDeltaMovement(0.0D, cur.y, 0.0D);
        }
    }
}
