package com.angelavatar.mods;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityEntry;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.capability.modules.BuiltinCapabilities;
import com.angelavatar.mods.capability.modules.GameInteractionHelper;
import com.angelavatar.mods.capability.modules.LocalAStarPathfinder;
import com.angelavatar.mods.capability.modules.LocomotionCapabilities;
import com.angelavatar.mods.command.AngelAvatarCommands;
import com.angelavatar.mods.command.AvatarCommand;
import com.angelavatar.mods.command.CommandArgsParser;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.vision.VisionTurn;

/**
 * v0.2 能力框架、指令解析、任务调度与内置子模块的无 GUI 单元测试套件。
 */
public final class CapabilityFrameworkTest {

    private static final class FakeContext implements AvatarRuntimeContext {
        private final String playerId;
        private final CapabilitySet set;
        private long gameTime;

        FakeContext(String playerId, CapabilitySet set, long initialTick) {
            this.playerId = playerId;
            this.set = set;
            this.gameTime = initialTick;
        }

        void setGameTime(long tick) {
            this.gameTime = tick;
        }

        @Override
        public String playerId() {
            return playerId;
        }

        @Override
        public long gameTime() {
            return gameTime;
        }

        @Override
        public AngelFakePlayer fakePlayer() {
            return null;
        }

        @Override
        public CapabilitySet capabilitySet() {
            return set;
        }
    }

    public static void main(String[] args) {
        testCapabilityIdCodeSegments();
        testCommandArgsParser();
        testBuiltinCapabilitiesRegistration();
        testInstanceIsolationAndModuleToggle();
        testCommandDispatchLifecycle();
        testParallelChannelsAndPreemption();
        testAttackPausesFollow();
        testNonInterruptibleQueueAndNextTaskLinks();
        testPrimitiveResults();
        testCooldownAndExceptionIsolation();
        testGameInteractionMathHelpers();
        com.angelavatar.mods.vision.AvatarVisionTest.run();
        com.angelavatar.mods.vision.BlockPanoramaTest.run();
        testVisionTurn();
        testJsonSchemaExportForLlm();
        testRuntimeStateCompactJsonExport();
        testCompletedTaskQueueAndDrain();
        testInstanceConnectionMode();
        testLocalAStarPathfinderAroundWall();
        testLocalAStarBridgeOverGap();
        testLocalAStarClimbLadder();
        testHandItemSwitcherRollSequence();
        testIdleChannelPreemptedByNormalTask();
        testLocalAStarPreferLadderDescentOver4BlockDrop();
        testAllFourConfigsAndSparseOverrideRoundTrip();
        testQueueParamPreventsPreemptionAndChainsFifo();
        testProtectedTaskQueueFifoAndCooldownQueue();
        testTickMarkedFailureRecordsFailedOutcome();
        testLocalAStarRepairPathAndTailAppend();
        testTaskFinishNotificationAndFollowTimeout();
        testMoveCoordModeAndStandHeightResolution();
        testLocalAStarDirectConnectAndTopLayerBounds();
        testParamSchemaHardening();
        testLimitConfigDefaultsAndParse();
        System.out.println("ALL 34 CAPABILITY FRAMEWORK TESTS PASSED.");
    }

    private static void testLocalAStarPathfinderAroundWall() {
        // 构造 9x5x9 网格：y=0 为实心地面，x=2 上 z=-2..2 有一堵 2 格高的墙（z=3 留门洞）
        int minX = -2, minY = 0, minZ = -4;
        int sx = 9, sy = 5, sz = 9;
        byte[] cells = new byte[sx * sy * sz];
        for (int z = minZ; z < minZ + sz; z++) {
            for (int x = minX; x < minX + sx; x++) {
                cells[((0 - minY) * sz + (z - minZ)) * sx + (x - minX)] =
                        com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        for (int z = -2; z <= 2; z++) {
            for (int y = 1; y <= 2; y++) {
                cells[((y - minY) * sz + (z - minZ)) * sx + (2 - minX)] =
                        com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                minX, minY, minZ, sx, sy, sz, cells);
        var path = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, 0, 1, 0, 4, 1, 0, 3);
        assertTrue(!path.isEmpty(), "A* 应绕过墙体找到到达 (4,1,0) 的路径");
        var last = path.get(path.size() - 1);
        assertTrue(Math.abs(last.x() - 4) <= 1 && Math.abs(last.z()) <= 1,
                "终点应靠近目标 (4,1,0)，实际: " + last);
        boolean passedThroughWall = path.stream().anyMatch(p -> p.x() == 2 && p.z() >= -2 && p.z() <= 2);
        assertTrue(!passedThroughWall, "路径不应穿过实心墙体");

        // 同一段障碍替换为单层栅栏，不能从栅栏顶抄近路。
        byte[] fenceCells = cells.clone();
        for (int z = -2; z <= 2; z++) {
            fenceCells[grid.indexOf(2, 1, z)] = LocalAStarPathfinder.CELL_BARRIER;
            fenceCells[grid.indexOf(2, 2, z)] = LocalAStarPathfinder.CELL_OPEN;
        }
        var fence = new LocalAStarPathfinder.VoxelGrid(minX, minY, minZ, sx, sy, sz, fenceCells);
        assertTrue(!fence.isStandable(2, 2, 0), "栅栏上方一格不能落脚");
        var detour = LocalAStarPathfinder.findGridPath(fence, 0, 1, 0, 4, 1, 0, 3);
        assertTrue(detour.stream().anyMatch(p -> p.x() >= 3)
                        && detour.stream().noneMatch(p -> p.x() == 2 && Math.abs(p.z()) <= 2),
                "A* 应绕过栅栏到达另一侧，实际: " + detour);

        // 将栅栏一侧铺成高一格的平台，普通方块仍应允许起跳登台。
        byte[] platformCells = fenceCells.clone();
        for (int z = minZ; z < minZ + sz; z++) {
            for (int x = 2; x < minX + sx; x++) {
                platformCells[grid.indexOf(x, 1, z)] = LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var platform = new LocalAStarPathfinder.VoxelGrid(minX, minY, minZ, sx, sy, sz, platformCells);
        var ascent = LocalAStarPathfinder.findGridPath(platform, 0, 1, 0, 4, 2, 0, 3);
        assertTrue(ascent.stream().anyMatch(p -> p.x() == 2 && p.y() == 2),
                "普通一格平台应能跳上，实际: " + ascent);
    }

    private static void testLocalAStarClimbLadder() {
        // 构造 6x8x5 网格：y=0 为底层地面，x=3..5 在 y=1..4 为二层高台，x=2 上 y=1..4 为垂直梯子
        int minX = 0, minY = 0, minZ = -2;
        int sx = 6, sy = 8, sz = 5;
        byte[] cells = new byte[sx * sy * sz];
        java.util.function.BiConsumer<int[], Byte> setCell = (p, code) -> {
            int idx = ((p[1] - minY) * sz + (p[2] - minZ)) * sx + (p[0] - minX);
            cells[idx] = code;
        };
        for (int z = minZ; z < minZ + sz; z++) {
            for (int x = minX; x < minX + sx; x++) {
                setCell.accept(new int[]{x, 0, z}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID);
            }
        }
        for (int x = 3; x <= 5; x++) {
            for (int y = 1; y <= 4; y++) {
                setCell.accept(new int[]{x, y, 0}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID);
            }
        }
        for (int y = 1; y <= 4; y++) {
            setCell.accept(new int[]{2, y, 0}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_CLIMBABLE);
        }
        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                minX, minY, minZ, sx, sy, sz, cells);
        var path = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, 0, 1, 0, 4, 5, 0, 3, false);
        assertTrue(!path.isEmpty(), "不允许搭桥时，A* 应通过梯子找到到达二层平台 (4,5,0) 的路径");
        var last = path.get(path.size() - 1);
        assertTrue(last.y() >= 4 && last.x() >= 3, "路径终点应登上二层高台，实际: " + last);
    }

    private static void testHandItemSwitcherRollSequence() {
        var shortSeq = com.angelavatar.mods.capability.modules.HandItemSwitcher.buildRollSequence(
                List.of(1, 3, 5), 7, 5);
        assertEq(List.of(1, 3, 5, 7), shortSeq, "非空中间格不超过上限时应按序全部经过并落在目标格");

        var sampledSeq = com.angelavatar.mods.capability.modules.HandItemSwitcher.buildRollSequence(
                List.of(1, 2, 4, 6, 8, 10, 12, 15, 20), 25, 4);
        assertEq(5, sampledSeq.size(), "超过上限时应均匀采样 4 个预览格 + 1 个目标格");
        assertEq(25, sampledSeq.get(sampledSeq.size() - 1), "末位必须落位目标格 25");
        for (int i = 1; i < sampledSeq.size(); i++) {
            assertTrue(sampledSeq.get(i) > sampledSeq.get(i - 1), "轮询序号必须严格递增");
        }
    }

    private static void testLocalAStarBridgeOverGap() {
        // 构造 8x8x5 网格：y=4 处 x=0..1 与 x=5..7 有实心地面，中间 x=2..4 为 4 格深沟（超过安全跌落高度 3）
        int minX = 0, minY = 0, minZ = 0;
        int sx = 8, sy = 8, sz = 5;
        byte[] cells = new byte[sx * sy * sz];
        for (int z = 0; z < sz; z++) {
            for (int x : new int[]{0, 1, 5, 6, 7}) {
                cells[(4 * sz + z) * sx + x] =
                        com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                minX, minY, minZ, sx, sy, sz, cells);
        var noBridge = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, 0, 5, 2, 6, 5, 2, 3, false);
        assertTrue(noBridge.isEmpty() || noBridge.get(noBridge.size() - 1).x() <= 1,
                "不允许搭桥时不应跨过 4 格深沟");

        var withBridge = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, 0, 5, 2, 6, 5, 2, 3, true);
        assertTrue(!withBridge.isEmpty() && withBridge.get(withBridge.size() - 1).x() >= 5,
                "允许搭桥时应规划跨沟路径直达对岸");
    }

    private static void testCapabilityIdCodeSegments() {
        int id = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x03);
        assertEq(0x13, id, "encode(0x1, 0x3) 应为 0x13");
        assertEq(0x1, CapabilityId.moduleId(id), "高 4 位子模块号应为 0x1");
        assertEq(0x3, CapabilityId.localSeq(id), "低 4 位序号应为 0x3");
        assertEq("0x13", CapabilityId.formatHex(id), "formatHex 应为 0x13");
        assertThrows(() -> CapabilityId.encode(0x10, 0), IllegalArgumentException.class, "moduleId 越界应抛异常");
        assertThrows(() -> CapabilityId.encode(0x1, 0x10), IllegalArgumentException.class, "localSeq 越界应抛异常");
    }

    private static void testCommandArgsParser() {
        Map<String, Object> parsed = CommandArgsParser.parse("x=10 y=64 z=-5 mode=sprint text=\"你好 世界\"");
        assertEq("10", parsed.get("x"), "x 解析");
        assertEq("64", parsed.get("y"), "y 解析");
        assertEq("-5", parsed.get("z"), "z 解析");
        assertEq("sprint", parsed.get("mode"), "mode 解析");
        assertEq("你好 世界", parsed.get("text"), "带空格双引号字符串解析");

        Map<String, Object> escaped = CommandArgsParser.parse("text=\"a \\\"b\\\" c\"");
        assertEq("a \"b\" c", escaped.get("text"), "转义双引号解析");

        assertThrows(() -> CommandArgsParser.parse("badtoken"), IllegalArgumentException.class, "缺少 = 应报错");
        assertThrows(() -> CommandArgsParser.parse("text=\"unclosed"), IllegalArgumentException.class, "未闭合引号应报错");
    }

    private static void testBuiltinCapabilitiesRegistration() {
        CapabilityRegistry registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);
        assertEq(46, registry.size(), "1.2.0-beta 应注册 46 项内置能力（含 chatroom）");
        assertTrue(registry.findByName("coop").isPresent(), "应包含 coop");
        assertTrue(registry.findByName("craft").isPresent(), "应包含 craft");
        assertTrue(registry.findByName("frenzy_attack").isPresent(), "应包含 frenzy_attack");
        assertTrue(registry.findByName("kill_aura").isPresent(), "应包含 kill_aura");
        var killAuraCap = registry.findByName("kill_aura").orElseThrow();
        assertEq(4, killAuraCap.paramsSchema().size(), "kill_aura 应包含 4 个可选参数");
        // AV-102 回归：未显式传参时，kill_aura 的三项配置型参数不得被 schema 默认值预填，以免覆盖 behavior.yml / overrides.json
        Map<String, Object> killAuraEmpty = ParamSchema.validateAndNormalize(killAuraCap.paramsSchema(), Map.of());
        assertEq(100, killAuraEmpty.get("duration_ticks"), "duration_ticks 应保留默认 100");
        assertTrue(!killAuraEmpty.containsKey("spin_speed"), "未传 spin_speed 时不应被默认值预填");
        assertTrue(!killAuraEmpty.containsKey("click_interval_ticks"), "未传 click_interval_ticks 时不应被默认值预填");
        assertTrue(!killAuraEmpty.containsKey("damage_scale"), "未传 damage_scale 时不应被默认值预填");
        Map<String, Object> killAuraExplicit = ParamSchema.validateAndNormalize(
                killAuraCap.paramsSchema(),
                Map.of("spin_speed", "120", "click_interval_ticks", "3", "damage_scale", "0.25"));
        assertEq(120.0D, killAuraExplicit.get("spin_speed"), "显式传入 spin_speed 应正常规范化");
        assertEq(3, killAuraExplicit.get("click_interval_ticks"), "显式传入 click_interval_ticks 应正常规范化");
        assertEq(0.25D, killAuraExplicit.get("damage_scale"), "显式传入 damage_scale 应正常规范化");
        assertThrows(() -> ParamSchema.validateAndNormalize(killAuraCap.paramsSchema(), Map.of("spin_speed", "300")),
                IllegalArgumentException.class, "spin_speed 越界应抛异常");
        assertTrue(registry.findByName("shield_creeper").isPresent(), "应包含 shield_creeper");
        assertTrue(registry.findByName("shield_block").isPresent(), "应包含 shield_block");
        assertEq(3, registry.findByName("shield_block").orElseThrow().paramsSchema().size(), "shield_block 应包含 3 个可选参数");
        assertTrue(registry.findByName("idle_fidget").isPresent(), "应包含 idle_fidget");
        assertTrue(registry.findByName("pickup_item").isPresent(), "应包含 pickup_item");
        assertTrue(registry.findByName("store_items").isPresent(), "应包含 store_items");
        assertTrue(registry.findByName("use_furnace").isPresent(), "应包含 use_furnace");
        assertTrue(registry.findByName("bury_shelter").isPresent(), "应包含 bury_shelter");
        assertTrue(registry.findByName("pillar_up").isPresent(), "应包含 pillar_up");
        assertTrue(registry.findByName("seal_entrance").isPresent(), "应包含 seal_entrance");
        assertTrue(registry.findByName("wait").isPresent(), "应包含 wait");
        assertTrue(registry.findByName("stop_all").isPresent(), "应包含 stop_all");
        assertTrue(registry.findByName("move").isPresent(), "应包含 move");
        assertTrue(registry.findByName("follow").isPresent(), "应包含 follow");
        assertTrue(registry.findByName("posture").isPresent(), "应包含 posture");
        assertTrue(registry.findByName("look_at").isPresent(), "应包含 look_at");
        assertTrue(registry.findByName("look_dir").isPresent(), "应包含 look_dir");
        assertTrue(registry.findByName("say").isPresent(), "应包含 say");
        assertTrue(registry.findByName("emote").isPresent(), "应包含 emote");
    }

    private static void testInstanceIsolationAndModuleToggle() {
        CapabilityRegistry registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);

        CapabilitySet setA = new CapabilitySet("avatar_a", registry);
        CapabilitySet setB = new CapabilitySet("avatar_b", registry);
        FakeContext ctxA = new FakeContext("avatar_a", setA, 100L);
        FakeContext ctxB = new FakeContext("avatar_b", setB, 100L);

        // 禁用 A 的 move，不影响 B
        CapabilityResult disRes = setA.setEnabledByAction("move", false, ctxA);
        assertTrue(disRes.isOk(), "禁用应成功");
        assertTrue(!setA.entry(LocomotionCapabilities.MOVE).orElseThrow().enabled(), "A.move 应禁用");
        assertTrue(setB.entry(LocomotionCapabilities.MOVE).orElseThrow().enabled(), "B.move 应仍启用");

        // 修改 A 的私有指令集，不影响 B
        setA.commandSet().unbind("say");
        assertTrue(!setA.commandSet().contains("say"), "A 已解绑 say");
        assertTrue(setB.commandSet().contains("say"), "B 仍保有 say");

        // 按子模块码段批量禁用 Locomotion (0x1)
        int toggled = setB.setModuleEnabled(CapabilityId.MODULE_LOCOMOTION, false, ctxB);
        assertEq(7, toggled, "0x1 子模块应批量禁用 7 项能力");
        CapabilityResult rejected = setB.executeByAction("move", Map.of("x", 1, "y", 64, "z", 1), ctxB);
        assertEq(CapabilityResult.Status.REJECTED, rejected.status(), "已禁用的能力应被拒绝");
    }

    private static void testCommandDispatchLifecycle() {
        CapabilityRegistry registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);

        CapabilitySet set = new CapabilitySet("angel_01", registry);
        FakeContext ctx = new FakeContext("angel_01", set, 10L);

        // 非法参数应拒绝
        CapabilityResult badArg = AngelAvatarCommands.dispatchTo(
                new AvatarCommand("angel_01", "move", AvatarCommand.Act.ACT,
                        Map.of("x", 10, "y", 64, "z", 0, "mode", "fly"),
                        AvatarCommand.Source.MINECRAFT_COMMAND, 2),
                set, ctx);
        assertEq(CapabilityResult.Status.REJECTED, badArg.status(), "非法枚举 mode=fly 应拒绝");

        // 启动持续任务 wait
        CapabilityResult started = AngelAvatarCommands.dispatchTo(
                new AvatarCommand("angel_01", "wait", AvatarCommand.Act.ACT,
                        Map.of("duration_ticks", 50),
                        AvatarCommand.Source.MINECRAFT_COMMAND, 2),
                set, ctx);
        assertEq(CapabilityResult.Status.ACCEPTED, started.status(), "wait 应返回 ACCEPTED");
        assertEq(1, set.runtime().currentTasks().size(), "cur_task_q 应有 1 个运行中任务");

        // 查询 status
        CapabilityResult status = AngelAvatarCommands.dispatchTo(
                new AvatarCommand("angel_01", "wait", AvatarCommand.Act.STATUS,
                        Map.of(), AvatarCommand.Source.MINECRAFT_COMMAND, 2),
                set, ctx);
        assertEq(CapabilityResult.Status.SUCCESS, status.status(), "status 查询应成功");
        assertEq("RUNNING", status.data().get("state"), "wait 状态应为 RUNNING");

        // stop 中止任务
        CapabilityResult stopped = AngelAvatarCommands.dispatchTo(
                new AvatarCommand("angel_01", "wait", AvatarCommand.Act.STOP,
                        Map.of(), AvatarCommand.Source.MINECRAFT_COMMAND, 2),
                set, ctx);
        assertEq(CapabilityResult.Status.CANCELLED, stopped.status(), "stop 应返回 CANCELLED");
        assertEq(0, set.runtime().currentTasks().size(), "中止后 cur_task_q 应为空");
        assertEq(CapabilityEntry.State.IDLE, set.entry(registry.findByName("wait").orElseThrow().id()).orElseThrow().state(),
                "中止后状态应恢复 IDLE");
    }

    private static void testAttackPausesFollow() {
        var builtins = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(builtins);
        var registry = new CapabilityRegistry();
        registry.register(builtins.findByName("follow").orElseThrow());
        var attack = builtins.findByName("attack").orElseThrow();
        var enemy = java.util.UUID.randomUUID();
        registry.register(new Capability(attack.id(), "attack", "", CapabilityChannel.HAND, true, true, 0,
                List.of(), new CapabilityHandler() {
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        task.bindTarget(enemy, ctx.capabilitySet().runtime());
                        return CapabilityResult.accepted(task.uuid(), "");
                    }
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        if (ctx.gameTime() == 170) return task.finishWith(CapabilityResult.failed("target_lost"));
                        if (ctx.gameTime() < 160) return false;
                        // 复用真实攻击的退出路径，模拟假人丢失。
                        return attack.handler().tick(ctx, task);
                    }
                }));
        var set = new CapabilitySet("guard", registry);
        var ctx = new FakeContext("guard", set, 100L);
        var runtime = set.runtime();
        var active = runtime.currentTasks();
        var events = new java.util.ArrayList<Map<String, Object>>();
        set.setTaskFinishListener((pid, completed, data) -> events.add(data));
        set.executeByAction("follow", Map.of("target", "Steve", "duration_ticks", 20), ctx);
        var follow = active.getFirst();
        var leader = java.util.UUID.randomUUID();
        follow.bindTarget(leader, runtime);
        ctx.setGameTime(105);
        set.executeByAction("attack", Map.of(), ctx);
        set.tick(105, ctx);
        assertEq(Task.State.SUSPEND, follow.state(), "锁定攻击目标后暂停跟随");
        assertEq(enemy, runtime.singleTarget(), "暂停期间优先保留攻击目标");
        assertTrue(set.formatRuntimeStateForModel(105).contains("\"suspended\":true"), "上报暂停状态");
        long revision = runtime.revision();
        ctx.setGameTime(130);
        set.tick(130, ctx);
        assertEq(revision, runtime.revision(), "持续暂停不重复刷新");
        assertTrue(events.isEmpty(), "暂停不产生终态");
        set.stopByAction("attack", ctx);
        ctx.setGameTime(131);
        set.tick(131, ctx);
        assertTrue(active.getFirst() == follow && follow.state() == Task.State.RUNNING, "恢复同一任务");
        assertEq(leader, runtime.singleTarget(), "恢复原目标");
        ctx.setGameTime(145);
        set.tick(145, ctx);
        assertEq(1, active.size(), "暂停时间不消耗跟随时长");
        ctx.setGameTime(146);
        set.tick(146, ctx);
        assertTrue(active.isEmpty() && events.size() == 2, "到期仅一次结束");

        ctx.setGameTime(150);
        set.executeByAction("attack", Map.of(), ctx);
        set.executeByAction("follow", Map.of("target", "Alex"), ctx);
        assertEq(Task.State.SUSPEND, active.getLast().state(), "先攻击再跟随也暂停");
        set.stopByAction("follow", ctx);
        set.executeByAction("follow", Map.of("target", "Steve"), ctx);
        var replacement = active.getLast();
        ctx.setGameTime(160);
        set.tick(160, ctx);
        assertEq(Task.State.SUSPEND, replacement.state(), "攻击结束当 tick 不抢移动");
        ctx.setGameTime(161);
        set.tick(161, ctx);
        assertTrue(active.size() == 1 && active.getFirst() == replacement
                && replacement.state() == Task.State.RUNNING, "仅恢复新跟随");
        set.executeByAction("attack", Map.of(), ctx);
        active.getLast().bindTarget(null, runtime);
        ctx.setGameTime(170);
        set.tick(170, ctx);
        assertEq(Task.State.RUNNING, replacement.state(), "无目标攻击不打断跟随");
        set.executeByAction("attack", Map.of(), ctx);
        set.tick(170, ctx);
        assertEq(Task.State.SUSPEND, replacement.state(), "攻击失败当 tick 保持暂停");
        ctx.setGameTime(171);
        set.tick(171, ctx);
        assertEq(Task.State.RUNNING, replacement.state(), "攻击失败后恢复");

    }

    private static void testParallelChannelsAndPreemption() {
        CapabilityRegistry registry = new CapabilityRegistry();
        AtomicInteger cancelCount = new AtomicInteger(0);

        int loco1 = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x0);
        int loco2 = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x1);
        int head1 = CapabilityId.encode(CapabilityId.MODULE_HEAD, 0x0);

        CapabilityHandler endlessHandler = new CapabilityHandler() {
            @Override
            public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                return CapabilityResult.accepted(task.uuid(), "started");
            }

            @Override
            public boolean tick(AvatarRuntimeContext ctx, Task task) {
                return false;
            }

            @Override
            public void onCancel(AvatarRuntimeContext ctx, Task task) {
                cancelCount.incrementAndGet();
            }
        };

        int hand = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x0);
        registry.register(new Capability(hand, "hand_a", "", CapabilityChannel.HAND, true, true, 0, List.of(), endlessHandler));
        registry.register(new Capability(loco1, "move_a", "", CapabilityChannel.LOCOMOTION, true, true, 0, List.of(), endlessHandler));
        registry.register(new Capability(loco2, "move_b", "", CapabilityChannel.LOCOMOTION, true, true, 0, List.of(), endlessHandler));
        registry.register(new Capability(head1, "look_a", "", CapabilityChannel.HEAD, true, true, 0, List.of(), endlessHandler));

        CapabilitySet set = new CapabilitySet("p1", registry);
        FakeContext ctx = new FakeContext("p1", set, 0L);

        // LOCOMOTION + HEAD 并行
        assertEq(CapabilityResult.Status.ACCEPTED, set.executeByAction("move_a", Map.of(), ctx).status(), "move_a 启动");
        assertEq(CapabilityResult.Status.ACCEPTED, set.executeByAction("look_a", Map.of(), ctx).status(), "look_a 并行启动");
        assertEq(2, set.runtime().currentTasks().size(), "不同通道任务应并行进入 cur_task_q");

        var finished = new java.util.ArrayList<Map<String, Object>>();
        set.setTaskFinishListener((pid, result, data) -> finished.add(data));
        var target = java.util.UUID.randomUUID();
        var active = set.runtime().currentTasks();
        active.getFirst().bindTarget(target, set.runtime());
        active.getLast().bindTarget(target, set.runtime());
        assertEq(target, set.runtime().singleTarget(), "同一目标只保留一席");
        active.getLast().bindTarget(java.util.UUID.randomUUID(), set.runtime());
        assertTrue(set.runtime().singleTarget() == null, "多目标按常规配额");
        // 同通道可打断任务抢占 move_a，但不影响 look_a
        assertEq(CapabilityResult.Status.ACCEPTED, set.executeByAction("move_b", Map.of(), ctx).status(), "move_b 抢占 move_a");
        assertEq(1, cancelCount.get(), "move_a 应触发 onCancel");
        assertEq("preempted", finished.getFirst().get("status"), "抢占独立终态");
        assertEq(false, finished.getFirst().get("notify"), "抢占只记录");
        assertTrue(finished.getFirst().containsKey("reason"), "保留抢占原因");
        assertEq(2, set.runtime().currentTasks().size(), "cur_task_q 仍应为 move_b + look_a 共 2 个任务");

        Task moving = active.stream().filter(t -> t.capabilityId() == loco2).findFirst().orElseThrow();
        moving.setTerrainStep(true);
        set.executeByAction("move_a", Map.of(), ctx);
        set.executeByAction("hand_a", Map.of(), ctx);
        assertEq(2, set.runtime().queuedCount(), "原子步骤期间移动和手部抢占都应等待");
        assertEq(1, cancelCount.get(), "未打断原子步骤");
        moving.setTerrainStep(false);
        set.runtime().tick(1, set, ctx);
        assertTrue(active.stream().anyMatch(t -> t.capabilityId() == hand), "释放手部后允许并行");
        moving.setTerrainStep(true);
        set.runtime().stopAll(set, ctx, "低血量生存反射中断");
        assertTrue(active.isEmpty() && set.runtime().queuedCount() == 0, "紧急避险能够中断原子步骤");
    }

    private static void testNonInterruptibleQueueAndNextTaskLinks() {
        CapabilityRegistry registry = new CapabilityRegistry();
        int capId = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x0);

        registry.register(new Capability(capId, "hand_job", "", CapabilityChannel.HAND, false, true, 0,
                List.of(ParamSchema.optional("ticks", ParamSchema.ParamType.INT, 2)),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        int ticks = ((Number) args.get("ticks")).intValue();
                        task.putState("end", ctx.gameTime() + ticks);
                        return CapabilityResult.accepted(task.uuid(), "running");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return ctx.gameTime() >= task.getState("end", Long.class);
                    }
                }));

        CapabilitySet set = new CapabilitySet("p1", registry);
        FakeContext ctx = new FakeContext("p1", set, 0L);

        // 第 1 个立即运行，第 2、3 个不可打断进入 task_q
        CapabilityResult r1 = set.executeByAction("hand_job", Map.of("ticks", 2), ctx);
        CapabilityResult r2 = set.executeByAction("hand_job", Map.of("ticks", 2), ctx);
        CapabilityResult r3 = set.executeByAction("hand_job", Map.of("ticks", 2), ctx);

        assertEq(1, set.runtime().currentTasks().size(), "运行中应为 1 个");
        assertEq(2, set.runtime().taskQueue().size(), "排队中应为 2 个");
        assertEq(r3.taskUuid(), set.runtime().taskQueue().get(0).nextTaskUuid(), "队首 next_task_uuid 应指向下一个任务");
        assertTrue(set.runtime().taskQueue().get(1).nextTaskUuid() == null, "队尾 next_task_uuid 应为 null");

        // 推进到 tick=2：r1 完成，r2 自动出队启动
        ctx.setGameTime(2L);
        set.tick(2L, ctx);
        assertEq(1, set.runtime().currentTasks().size(), "r2 应已开始运行");
        assertEq(r2.taskUuid(), set.runtime().currentTasks().get(0).uuid(), "当前运行应为 r2");
        assertEq(1, set.runtime().taskQueue().size(), "剩余排队应为 1 个 (r3)");
        assertTrue(r1.taskUuid() != null, "r1 uuid 非空");
    }

    private static void testPrimitiveResults() {
        CapabilityRegistry registry = new CapabilityRegistry();
        var payload = Map.<String, Object>of("counts", List.of(Map.of("count", 42)), "status", "embedded");
        registry.register(new Capability(1, "scan", "", CapabilityChannel.NONE, true, true, 10, List.of(),
                (ctx, task, args) -> CapabilityResult.success("查询完成", payload)));
        registry.register(new Capability(2, "multi", "", CapabilityChannel.HAND, false, true, 0, List.of(),
                new CapabilityHandler() {
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "开始");
                    }
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return task.finishWith(CapabilityResult.failed("材料不足", payload));
                    }
                }));
        registry.register(new Capability(3, "deny", "", CapabilityChannel.NONE, true, true, 0, List.of(),
                (ctx, task, args) -> CapabilityResult.rejected("无法启动")));
        CapabilitySet set = new CapabilitySet("p1", registry);
        FakeContext ctx = new FakeContext("p1", set, 10L);
        var events = new java.util.ArrayList<Map<String, Object>>();
        set.setTaskFinishListener((pid, done, data) -> events.add(data));
        var result = set.executeByAction("scan", Map.of(), ctx, new Task.Source("batch", 2));
        var event = events.getFirst();
        assertEq(result.taskUuid().toString(), event.get("task_id"), "即时结果 ID 一致");
        assertEq("batch", event.get("request_id"), "原始批次");
        assertEq(2, event.get("task_index"), "原始位置");
        assertEq("completed", event.get("status"), "结果不覆盖主字段");
        assertEq("查询完成", event.get("message"), "成功消息");
        assertEq(payload, event.get("result"), "完整返回数据");
        assertEq(false, event.get("notify"), "查询默认静默");
        set.executeByAction("scan", Map.of(), ctx);
        set.executeByAction("unknown", Map.of(), ctx);
        set.executeByAction("multi", Map.of("bad", true), ctx);
        set.executeByAction("deny", Map.of(), ctx);
        set.setEnabledByAction("deny", false, ctx);
        set.executeByAction("deny", Map.of(), ctx);
        assertEq(6, events.size(), "五种拒绝各记录一次");
        for (var rejected : events.subList(1, 6)) {
            assertEq("rejected", rejected.get("status"), "拒绝有独立终态");
            assertTrue(rejected.containsKey("reason"), "保留原因");
            assertEq(false, rejected.get("notify"), "拒绝避免重复唤醒");
        }
        var first = set.executeByAction("multi", Map.of(), ctx);
        var second = set.executeByAction("multi", Map.of(), ctx, new Task.Source("batch", 4));
        assertEq(6, events.size(), "接受和排队不提前上报");
        ctx.setGameTime(100000L);
        set.tick(100000L, ctx);
        assertEq(first.taskUuid().toString(), events.getLast().get("task_id"), "持续任务 ID");
        assertEq("failed", events.getLast().get("status"), "多阶段失败不能误报成功");
        assertEq("材料不足", events.getLast().get("reason"), "持续任务失败原因");
        assertEq(payload, events.getLast().get("result"), "持续任务保留返回值");
        assertEq(true, events.getLast().get("notify"), "失败唤醒");
        set.tick(100001L, ctx);
        assertEq(second.taskUuid().toString(), events.getLast().get("task_id"), "排队不超时");
        assertEq(4, events.getLast().get("task_index"), "排队保留关联");
        assertEq(payload, set.runtime().completedTasks().getLast().result(), "本地历史保留结果");
        for (int i = 0; i < 40; i++) set.executeByAction("unknown", Map.of(), ctx);
        assertEq(32, set.runtime().drainCompletedTasks().size(), "完成历史有界");
        assertTrue(set.runtime().completedTasks().isEmpty(), "清空诊断记录");
    }

    private static void testCooldownAndExceptionIsolation() {
        CapabilityRegistry registry = new CapabilityRegistry();
        int cdCap = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x0);
        int errCap = CapabilityId.encode(CapabilityId.MODULE_DEBUG, 0x1);

        registry.register(new Capability(cdCap, "ping", "", CapabilityChannel.NONE, true, true, 10, List.of(),
                (ctx, task, args) -> CapabilityResult.success("pong")));
        registry.register(new Capability(errCap, "boom", "", CapabilityChannel.NONE, true, true, 0, List.of(),
                (ctx, task, args) -> {
                    throw new IllegalStateException("模拟故障");
                }));

        CapabilitySet set = new CapabilitySet("p1", registry);
        FakeContext ctx = new FakeContext("p1", set, 100L);

        assertEq(CapabilityResult.Status.SUCCESS, set.executeByAction("ping", Map.of(), ctx).status(), "首次执行成功");
        assertEq(CapabilityResult.Status.REJECTED, set.executeByAction("ping", Map.of(), ctx).status(), "冷却期内应拒绝");

        ctx.setGameTime(110L);
        set.tick(110L, ctx);
        assertEq(CapabilityResult.Status.SUCCESS, set.executeByAction("ping", Map.of(), ctx).status(), "冷却到期后应可再次执行");

        // 异常不崩服并记录 ERROR 状态
        CapabilityResult errRes = set.executeByAction("boom", Map.of(), ctx);
        assertEq(CapabilityResult.Status.FAILED, errRes.status(), "异常应转为 FAILED");
        CapabilityEntry errEntry = set.entry(errCap).orElseThrow();
        assertEq(CapabilityEntry.State.ERROR, errEntry.state(), "异常后条目应为 ERROR");
        assertTrue(errEntry.lastError().contains("模拟故障"), "应记录 lastError");
    }

    private static void testVisionTurn() {
        var registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);
        for (String name : List.of("look_at", "look_dir", "move", "attack", "craft", "idle_fidget", "use_furnace")) {
            assertTrue(registry.findByName(name).orElseThrow().controlsLook(), name + " 应优先控制视角");
        }
        for (String name : List.of("say", "wait", "select_slot", "query_blocks", "sight")) {
            assertTrue(!registry.findByName(name).orElseThrow().controlsLook(), name + " 不应阻止观察转向");
        }
        var set = new CapabilitySet("vision", registry);
        var ctx = new FakeContext("vision", set, 10L);
        var runtime = set.runtime();
        var steps = new java.util.ArrayList<Float>();
        var turn = new VisionTurn(yaw -> {
            steps.add(yaw);
            return yaw == 90.0F;
        });
        set.executeByAction("wait", Map.of("duration_ticks", 40), ctx);
        set.tick(10L, ctx);
        for (int i = 0; i < 32; i++) {
            turn.request(0, 10L);
            turn.tick(10L, runtime.lastLookTick());
        }
        assertEq(List.of(-180.0F), steps, "同 tick 批量观察只推进一次，北为 -180");
        turn.tick(11L, runtime.lastLookTick());
        turn.request(180, 12L);
        turn.request(90, 12L);
        turn.tick(12L, runtime.lastLookTick());
        assertEq(List.of(-180.0F, -180.0F, -90.0F), steps, "一次请求可持续推进，新方向覆盖旧方向");
        assertEq(1, runtime.currentTasks().size(), "观察不抢占等待任务");
        assertTrue(runtime.completedTasks().isEmpty() && runtime.taskQueue().isEmpty(), "转向不产生任务和回执");

        ctx.setGameTime(13L);
        set.executeByAction("look_dir", Map.of("yaw", 0, "pitch", 0), ctx);
        assertEq(13L, runtime.lastLookTick(), "瞬时转头也要保护");
        turn.tick(13L, runtime.lastLookTick());
        turn.tick(14L, runtime.lastLookTick());
        assertEq(3, steps.size(), "遇显式转向立即丢弃，下一 tick 不回头");

        ctx.setGameTime(15L);
        set.executeByAction("look_at", Map.of("target", "Alex", "track", true), ctx);
        ctx.setGameTime(16L);
        turn.request(0, 16L);
        set.tick(16L, ctx);
        turn.tick(16L, runtime.lastLookTick());
        assertEq(16L, runtime.lastLookTick(), "运行中的视角任务优先");
        set.stopByAction("look_at", ctx);
        turn.tick(17L, runtime.lastLookTick());
        assertEq(3, steps.size(), "互斥期间的请求不排队");
        turn.request(270, 18L);
        turn.tick(18L, runtime.lastLookTick());
        turn.tick(19L, runtime.lastLookTick());
        assertEq(List.of(-180.0F, -180.0F, -90.0F, 90.0F), steps, "向西对准后停止");
    }

    private static void testGameInteractionMathHelpers() {
        assertEq(3, GameInteractionHelper.safeFallHeightForLevel(0), "无摔落保护安全高度 3 格");
        assertEq(7, GameInteractionHelper.safeFallHeightForLevel(4), "摔落保护 IV 安全高度 7 格");
        assertEq(7, GameInteractionHelper.safeFallHeightForLevel(99), "超限等级应封顶 7 格");

        float[] lookSouth = GameInteractionHelper.computeLookAngles(0, 64, 0, 0, 64, 10);
        assertTrue(Math.abs(lookSouth[0]) < 0.01f && Math.abs(lookSouth[1]) < 0.01f, "朝正南 (+Z) 应为 yaw=0, pitch=0");
    }

    @SuppressWarnings("unchecked")
    private static void testJsonSchemaExportForLlm() {
        CapabilityRegistry registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);
        CapabilitySet set = new CapabilitySet("angel_llm", registry);
        FakeContext ctx = new FakeContext("angel_llm", set, 0L);

        // 禁用 move、解绑 emote，均不应出现在导出结果中
        set.setEnabledByAction("move", false, ctx);
        set.commandSet().unbind("emote");

        Map<String, Object> manifest = set.exportEnabledJsonSchema();
        assertEq("angel_llm", manifest.get("player_id"), "player_id 匹配");
        List<Map<String, Object>> caps = (List<Map<String, Object>>) manifest.get("capabilities");
        assertEq(40, caps.size(), "42 项默认启用能力禁用 1 项并解绑 1 项后应导出 40 项");

        String json = set.formatEnabledJsonSchema();
        assertTrue(!json.contains("\n"), "紧凑 JSON 不应包含换行缩进");
        assertTrue(!json.contains("\"handler\""), "导出结果绝不能包含 handler");
        assertTrue(!json.contains("\"name\":\"move\""), "被禁用的 move 不应导出");
        assertTrue(!json.contains("\"name\":\"emote\""), "未绑定指令集的 emote 不应导出");
        assertTrue(json.contains("\"task_queue_format\""), "应包含面向任务队列生成的格式说明");
        assertTrue(json.contains("\"name\":\"follow\""), "已启用的 follow 应导出");
        assertTrue(json.contains("\"enum\":[\"walk\",\"sprint\"]"), "ENUM 约束应转为标准 JSON Schema enum");
        assertTrue(json.contains("\"minimum\":1") && json.contains("\"maximum\":72000"), "数值范围应转为 minimum/maximum");
        assertTrue(!json.contains("examples"), "不附带示例字段以控制上下文长度");
    }

    private static void testRuntimeStateCompactJsonExport() {
        CapabilityRegistry registry = new CapabilityRegistry();
        int capA = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x0);
        int capB = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x0);

        registry.register(new Capability(capA, "move", "移动到目标", CapabilityChannel.LOCOMOTION, false, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "moving");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return false;
                    }
                }));
        registry.register(new Capability(capB, "ping", "冷却测试", CapabilityChannel.NONE, true, true, 15, List.of(),
                (ctx, task, args) -> CapabilityResult.success("pong")));

        CapabilitySet set = new CapabilitySet("angel_state", registry);
        FakeContext ctx = new FakeContext("angel_state", set, 100L);

        // 1 个运行中，1 个排队中，1 个进入冷却（剩余 15 tick）
        set.execute(capA, Map.of(), ctx);
        set.execute(capA, Map.of(), ctx);
        set.execute(capB, Map.of(), ctx);

        String runtimeJson = set.formatRuntimeStateForModel(100L);
        assertTrue(!runtimeJson.contains("\n"), "RuntimeContext 状态应为紧凑单行 JSON");
        assertTrue(runtimeJson.contains("\"tick\":100"), "应包含当前服务端 tick");
        assertTrue(runtimeJson.contains(set.runtime().currentTasks().getFirst().uuid().toString()), "运行任务 ID");
        assertTrue(runtimeJson.contains(set.runtime().taskQueue().getFirst().uuid().toString()), "等待任务 ID");
        assertTrue(!runtimeJson.contains("end_time") && !runtimeJson.contains("start_time"), "无任务时间窗");
        assertTrue(!runtimeJson.contains("parameters"), "不应重复上报能力定义");

        String fullStateJson = set.formatRuntimeStateForModel(100L);
        assertTrue(fullStateJson.contains("\"player_id\":\"angel_state\""), "应包含 player_id");
        assertTrue(fullStateJson.contains("\"cooldowns\":{\"ping\":15}"), "仅在存在冷却时附带剩余冷却 tick");
        assertTrue(!fullStateJson.contains("\"done\""), "任务终态不进入 state");
        long rev = set.runtime().revision();
        set.tick(115L, ctx);
        assertTrue(set.runtime().revision() > rev, "冷却结束触发同步");
    }

    private static void testCompletedTaskQueueAndDrain() {
        CapabilityRegistry registry = new CapabilityRegistry();
        int capHold = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x0);
        int capErr = CapabilityId.encode(CapabilityId.MODULE_DEBUG, 0x1);

        registry.register(new Capability(capHold, "hold", "", CapabilityChannel.LOCOMOTION, false, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "holding");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return false;
                    }
                }));
        registry.register(new Capability(capErr, "boom", "", CapabilityChannel.NONE, true, true, 0, List.of(),
                (ctx, task, args) -> CapabilityResult.failed("目标不可达")));

        CapabilitySet set = new CapabilitySet("p_done", registry);
        FakeContext ctx = new FakeContext("p_done", set, 10L);

        var events = new java.util.ArrayList<Map<String, Object>>();
        set.setTaskFinishListener((pid, result, data) -> events.add(data));
        set.execute(capHold, Map.of(), ctx);
        set.execute(capHold, Map.of(), ctx);
        set.execute(capErr, Map.of(), ctx);
        set.runtime().stopAll(set, ctx);
        assertEq(List.of("failed", "cancelled", "cancelled"), events.stream().map(e -> e.get("status")).toList(), "各终态只记录一次");
        assertEq("目标不可达", events.getFirst().get("reason"), "保留失败原因");
        assertEq(true, events.getFirst().get("notify"), "失败请求唤醒");
        assertTrue(!set.formatRuntimeStateForModel(15L).contains("\"done\""), "查询不含终态");
        assertEq(3, set.runtime().completedTasks().size(), "查询不消费本地历史");
    }

    private static void testInstanceConnectionMode() {
        var legacy = new com.angelavatar.mods.config.ModelEntry(
                "二号", "a2", "default", "", "wss://example.org/path", "bot_2", "");
        assertEq("", legacy.astrbotToken(), "未配置时不回退全局 Token");
        assertEq("MOD_TO_BOT_WSS", legacy.connectionMode().name(), "旧地址保留 WSS");
        var ws = com.angelavatar.mods.config.ModelEntry.Mode.MOD_TO_BOT_WS;
        var wss = legacy.connectionMode();
        assertEq("ws://", ws.editorAddress(""), "空白预填 WS");
        assertEq("wss://", wss.editorAddress("ws://"), "切换空白协议");
        assertEq("", wss.address("wss://"), "裸协议不能作为连接目标");
        assertEq("wss://host:6199/path", com.angelavatar.mods.config.ModelEntry.Mode.normalizePaste(
                "ws://wss://host:6199/path"), "粘贴协议优先");
        assertEq("wss://host:6199/path", wss.address("wss://wss://host:6199/path"), "重复前缀归一化");
        for (String old : java.util.List.of("BOT_TO_MOD_WS", "BOT_TO_MOD_WSS")) {
            assertEq("BOT_TO_MOD", com.angelavatar.mods.config.ModelEntry.Mode.parse(old).name(), "旧监听模式迁移");
        }
        assertEq("ws://example.org/path", com.angelavatar.mods.config.ModelEntry.Mode.MOD_TO_BOT_WS
                .address(legacy.astrbotUrl()), "切换协议保留路径");
    }

    private static void testIdleChannelPreemptedByNormalTask() {
        CapabilityRegistry registry = new CapabilityRegistry();
        final boolean[] idleCancelled = {false};
        int idleId = CapabilityId.encode(CapabilityId.MODULE_DEBUG, 0x0A);
        int moveId = CapabilityId.encode(CapabilityId.MODULE_DEBUG, 0x0B);

        registry.register(new Capability(
                idleId, "test_idle", "测试待机动作", CapabilityChannel.IDLE, true, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "idle running");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return false;
                    }

                    @Override
                    public void onCancel(AvatarRuntimeContext ctx, Task task) {
                        idleCancelled[0] = true;
                    }
                }
        ));
        registry.register(new Capability(
                moveId, "test_move", "测试普通动作", CapabilityChannel.LOCOMOTION, true, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "move running");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        return false;
                    }
                }
        ));

        CapabilitySet set = new CapabilitySet("idle_bot", registry);
        FakeContext ctx = new FakeContext("idle_bot", set, 10L);

        CapabilityResult r1 = set.execute(idleId, Map.of(), ctx);
        assertEq(CapabilityResult.Status.ACCEPTED, r1.status(), "空闲时 IDLE 任务应启动");
        assertEq(1, set.runtime().currentTasks().size(), "应有 1 个运行中的 IDLE 任务");

        CapabilityResult r2 = set.execute(moveId, Map.of(), ctx);
        assertEq(CapabilityResult.Status.ACCEPTED, r2.status(), "普通任务应正常启动");
        assertTrue(idleCancelled[0], "IDLE 任务应被高优先级任务打断");
        assertEq(1, set.runtime().currentTasks().size(), "仅剩普通任务运行");
        assertTrue(set.runtime().completedTasks().isEmpty(), "IDLE 被打断不应污染 done_task_q");

        CapabilityResult r3 = set.execute(idleId, Map.of(), ctx);
        assertEq(CapabilityResult.Status.REJECTED, r3.status(), "忙碌时 IDLE 任务应被拒绝");
    }

    private static void testLocalAStarPreferLadderDescentOver4BlockDrop() {
        int minX = 0, minY = 0, minZ = 0;
        int sizeX = 4, sizeY = 7, sizeZ = 6;
        byte[] cells = new byte[sizeX * sizeY * sizeZ];
        java.util.Arrays.fill(cells, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_OPEN);

        java.util.function.BiConsumer<int[], Byte> setCell = (p, v) -> {
            int idx = ((p[1] - minY) * sizeZ + (p[2] - minZ)) * sizeX + (p[0] - minX);
            cells[idx] = v;
        };
        for (int x = 0; x < sizeX; x++) {
            for (int z = 0; z < sizeZ; z++) {
                setCell.accept(new int[]{x, 0, z}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID);
            }
        }
        for (int x = 0; x <= 2; x++) {
            for (int y = 1; y <= 4; y++) {
                for (int z = 2; z <= 4; z++) {
                    setCell.accept(new int[]{x, y, z}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID);
                }
            }
        }
        for (int y = 1; y <= 4; y++) {
            setCell.accept(new int[]{1, y, 1}, com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_CLIMBABLE);
        }

        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                minX, minY, minZ, sizeX, sizeY, sizeZ, cells);
        var path = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, 1, 5, 3, 1, 1, 0, 5, false);
        assertTrue(!path.isEmpty(), "下梯子寻路应返回有效路径");
        long ladderSteps = path.stream()
                .filter(p -> p.x() == 1 && p.z() == 1 && p.y() >= 1 && p.y() <= 4)
                .count();
        assertTrue(ladderSteps >= 3, "下 4 格高台应沿梯子逐格下降而非直接跳崖，实际梯子格数=" + ladderSteps);
    }

    private static void testAllFourConfigsAndSparseOverrideRoundTrip() {
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("angelavatar_cfg_test");
            try {
                // 1. 首次零配置加载：应自动创建默认配置（含空 models.yml）而不报错
                com.angelavatar.mods.config.AvatarConfig.load(tmp);
                assertEq(0, com.angelavatar.mods.config.AvatarConfig.models.size(), "首次加载默认 models 应为空列表");

                var network = com.angelavatar.mods.config.AvatarConfig.network;
                assertTrue(network.enabled() && network.port() == 6200 && network.host().equals("127.0.0.1")
                        && !network.serverToken().isEmpty(), "首次自动生成全局回环监听配置");

                var eventFile = tmp.resolve("angelavatar/events.yml");
                assertTrue(java.nio.file.Files.isRegularFile(eventFile), "首次加载生成事件策略");
                java.nio.file.Files.writeString(eventFile, "normal_per_second: 7\nevents:\n  damage: {cooldown_ticks: 15}\n");

                // 2. 保存并重载 common.yml
                var common = new com.angelavatar.mods.config.ModSettings(40, false, true, 15, true, true);
                com.angelavatar.mods.config.AvatarConfig.saveCommon(common);

                // 3. 保存并重载 behavior.yml（覆盖全部 19 项含权限、睡觉豁免、3 项待机子开关）
                var beh = new com.angelavatar.mods.config.BehaviorConfig(
                        false, 0.50D, false, 9.0D, false, 4000, 2, 0.4D,
                        true, 5.0D, 12.0D, 0.80D, 0.6D, 2.5D,
                        com.angelavatar.mods.config.BehaviorConfig.INV_READ_ONLY, false,
                        true, false, true,
                        true,
                        false, 8, 25, 180,
                        95.0D, 2, 0.4D
                );
                com.angelavatar.mods.config.AvatarConfig.saveBehavior(beh);

                // 4. 保存并重载 telemetry.yml
                var cols = new java.util.LinkedHashMap<>(com.angelavatar.mods.config.TelemetryConfig.DEFAULTS.collectors());
                cols.put("pose", new com.angelavatar.mods.config.CollectorPolicy(true, true, 3.0D, 0.25D));
                var tel = new com.angelavatar.mods.config.TelemetryConfig(true, cols);
                com.angelavatar.mods.config.AvatarConfig.saveTelemetry(tel);

                // 5. 保存并重载 models.yml
                var m1 = new com.angelavatar.mods.config.ModelEntry("测试机", "bot_001", "default", "Notch", "ws://127.0.0.1:6199", "b1", "t1", com.angelavatar.mods.config.ModelEntry.Mode.BOT_TO_MOD);
                var m2 = new com.angelavatar.mods.config.ModelEntry("另一个", "bot_002", "default", "", "", "b1",
                        "", com.angelavatar.mods.config.ModelEntry.Mode.BOT_TO_MOD);
                assertEq(null, com.angelavatar.mods.config.AvatarConfig.validateBinding(List.of(m1), "", m2), "B2M 可重复 Bot ID");
                assertTrue(com.angelavatar.mods.config.AvatarConfig.validateBinding(List.of(m1), "", m1) != null,
                        "新增同名记录不可覆盖");
                assertEq(null, com.angelavatar.mods.config.AvatarConfig.validateBinding(List.of(m1), "bot_001", m1),
                        "编辑自身允许保留 Player ID");
                com.angelavatar.mods.config.AvatarConfig.saveModels(List.of(m1));

                // 6. 保存单实例稀疏覆盖（覆写权限、翻箱开关、A* 扩展数与待机最小间隔）
                var ov = new com.angelavatar.mods.config.AvatarBehaviorOverride();
                ov.playerInventoryAccess = com.angelavatar.mods.config.BehaviorConfig.INV_OP_ONLY;
                ov.idlePeekContainer = Boolean.FALSE;
                ov.pathfindingMaxExpansions = 6000;
                ov.idleFidgetIntervalMinSeconds = 10.0D;
                ov.craftAutoDeps = Boolean.FALSE;
                ov.avatarChatEnabled = Boolean.TRUE;
                ov.killAuraSpinSpeed = 120.0D;
                ov.killAuraClickIntervalTicks = 1;
                ov.killAuraDamageScale = 0.3D;
                com.angelavatar.mods.config.AvatarConfig.saveOverride("bot_001", ov);

                // 重新从磁盘全量 load 验证往返一致
                com.angelavatar.mods.config.AvatarConfig.load(tmp);
                assertEq(40, com.angelavatar.mods.config.AvatarConfig.settings.healthLimit(), "common healthLimit 往返");
                assertEq(false, com.angelavatar.mods.config.AvatarConfig.settings.enablePvp(), "common enablePvp 往返");
                assertEq(network, com.angelavatar.mods.config.AvatarConfig.network, "重载不能轮换 Server Token");
                assertEq(m1, com.angelavatar.mods.config.AvatarConfig.models.get(0), "模式和实例 Token 往返");

                assertEq(com.angelavatar.mods.config.BehaviorConfig.INV_READ_ONLY,
                        com.angelavatar.mods.config.AvatarConfig.behavior.playerInventoryAccess(), "behavior 背包权限往返");
                assertEq(false, com.angelavatar.mods.config.AvatarConfig.behavior.exemptFromSleepRatio(), "behavior 睡觉豁免往返");
                assertEq(false, com.angelavatar.mods.config.AvatarConfig.behavior.idleLookAround(), "behavior 待机张望往返");
                assertEq(true, com.angelavatar.mods.config.AvatarConfig.behavior.craftAutoDeps(), "behavior 合成递归前置往返");
                assertEq(false, com.angelavatar.mods.config.AvatarConfig.behavior.avatarChatEnabled(), "behavior 假人互听协作往返");
                assertEq(8, com.angelavatar.mods.config.AvatarConfig.behavior.avatarChatFenceLimit(), "behavior 互聊围栏上限往返");
                assertEq(95.0D, com.angelavatar.mods.config.AvatarConfig.behavior.killAuraSpinSpeed(), "behavior 杀戮光环转速往返");
                assertEq(2, com.angelavatar.mods.config.AvatarConfig.behavior.killAuraClickIntervalTicks(), "behavior 杀戮光环间隔往返");
                assertEq(0.4D, com.angelavatar.mods.config.AvatarConfig.behavior.killAuraDamageScale(), "behavior 杀戮光环伤害倍率往返");

                var eventConfig = com.angelavatar.mods.config.AvatarConfig.events;
                assertEq(7, eventConfig.normalPerSecond(), "重载普通事件额度");
                assertEq(15, eventConfig.rules().get(com.angelavatar.mods.bridge.event.EventRegistry.DAMAGE).cooldownTicks(),
                        "重载独立冷却");
                assertEq(true, com.angelavatar.mods.config.AvatarConfig.telemetry.debug(), "telemetry debug 往返");
                assertEq(3.0D, com.angelavatar.mods.config.AvatarConfig.telemetry.policy("pose").intervalSeconds(), "telemetry pose 周期往返");

                assertEq(1, com.angelavatar.mods.config.AvatarConfig.models.size(), "models 列表往返");
                assertEq("bot_001", com.angelavatar.mods.config.AvatarConfig.models.get(0).playerId(), "models playerId 往返");

                // 校验稀疏覆盖合并生效：覆写项优先，未覆写项继承全局
                var eff = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior("bot_001");
                assertEq(com.angelavatar.mods.config.BehaviorConfig.INV_OP_ONLY, eff.playerInventoryAccess(), "单实例覆写背包权限应生效");
                assertEq(false, eff.idlePeekContainer(), "单实例覆写翻箱开关应生效");
                assertEq(6000, eff.pathfindingMaxExpansions(), "单实例覆写 A* 最大扩展数应生效");
                assertEq(10.0D, eff.idleFidgetIntervalMinSeconds(), "单实例覆写待机最小间隔应生效");
                assertEq(true, eff.idleFidgetBag(), "单实例未覆写项应继承全局");
                assertEq(false, eff.craftAutoDeps(), "单实例覆写合成递归前置应生效");
                assertEq(true, eff.avatarChatEnabled(), "单实例覆写假人互听协作应生效");
                assertEq(120.0D, eff.killAuraSpinSpeed(), "单实例覆写杀戮光环转速应生效");
                assertEq(1, eff.killAuraClickIntervalTicks(), "单实例覆写杀戮光环间隔应生效");
                assertEq(0.3D, eff.killAuraDamageScale(), "单实例覆写杀戮光环伤害倍率应生效");

                var modelsPath = tmp.resolve("angelavatar/models.yml");
                var savedYaml = java.nio.file.Files.readString(modelsPath);
                var duplicate = savedYaml.substring(savedYaml.indexOf("  - display_name:"));
                java.nio.file.Files.writeString(modelsPath, savedYaml.replace("bot_001", "conflict") +
                        duplicate.replace("bot_001", "conflict"));
                com.angelavatar.mods.config.AvatarConfig.load(tmp);
                assertEq(List.of(m1), com.angelavatar.mods.config.AvatarConfig.models, "冲突重载不能覆盖原配置");

                // 清空覆盖后自动移除条目并完全恢复继承全局
                com.angelavatar.mods.config.AvatarConfig.saveOverride("bot_001", new com.angelavatar.mods.config.AvatarBehaviorOverride());
                assertEq(com.angelavatar.mods.config.BehaviorConfig.INV_READ_ONLY,
                        com.angelavatar.mods.config.AvatarConfig.effectiveBehavior("bot_001").playerInventoryAccess(),
                        "清空覆写后应恢复继承全局");
            } finally {
                // 恢复默认内存态以免影响后续测试
                com.angelavatar.mods.config.AvatarConfig.settings = com.angelavatar.mods.config.ModSettings.DEFAULTS;
                com.angelavatar.mods.config.AvatarConfig.behavior = com.angelavatar.mods.config.BehaviorConfig.DEFAULTS;
                com.angelavatar.mods.config.AvatarConfig.events = com.angelavatar.mods.config.EventConfig.DEFAULTS;
                com.angelavatar.mods.config.AvatarConfig.telemetry = com.angelavatar.mods.config.TelemetryConfig.DEFAULTS;
                com.angelavatar.mods.config.AvatarConfig.overrides.clear();
                com.angelavatar.mods.config.AvatarConfig.models.clear();
            }
        } catch (java.io.IOException e) {
            throw new AssertionError("配置往返测试 IO 异常: " + e.getMessage(), e);
        }
    }

    private static void testQueueParamPreventsPreemptionAndChainsFifo() {
        CapabilityRegistry registry = new CapabilityRegistry();
        java.util.List<String> order = new java.util.ArrayList<>();
        int capSlash = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x0A);

        registry.register(new Capability(
                capSlash, "slash", "测试可抢占通道动作", CapabilityChannel.HAND, true, true, 0,
                List.of(ParamSchema.required("label", ParamSchema.ParamType.STRING)),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        order.add("start:" + args.get("label"));
                        task.putState("ticks", 0);
                        return CapabilityResult.accepted(task.uuid(), "running " + args.get("label"));
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        int n = task.getState("ticks", Integer.class) + 1;
                        task.putState("ticks", n);
                        if (n >= 2) {
                            order.add("done:" + task.args().get("label"));
                            return true;
                        }
                        return false;
                    }
                }));

        CapabilitySet set = new CapabilitySet("p_queue", registry);
        FakeContext ctx = new FakeContext("p_queue", set, 1L);

        // 1. 提交 A（立即运行）
        set.execute(capSlash, Map.of("label", "A"), ctx);
        // 2. 提交 B（queue=true）与 C（preempt=false）：不应抢占 A，按 FIFO 入队
        set.execute(capSlash, Map.of("label", "B", "queue", true), ctx);
        set.execute(capSlash, Map.of("label", "C", "preempt", false), ctx);

        assertEq(1, set.runtime().currentTasks().size(), "仅 A 正在运行");
        assertEq(2, set.runtime().taskQueue().size(), "B 和 C 应在等待队列中");

        // 推进 8 个 tick：A -> B -> C 严格按顺序依次完成
        for (long t = 2L; t <= 10L; t++) {
            ctx.setGameTime(t);
            set.tick(t, ctx);
        }

        assertEq(List.of("start:A", "done:A", "start:B", "done:B", "start:C", "done:C"), order,
                "queue=true / preempt=false 应禁止抢占并严格按 FIFO 顺序串行执行");
        String schemaJson = set.formatEnabledJsonSchema();
        assertTrue(schemaJson.contains("\"scheduling_hint\""), "导出的能力清单应包含调度提示");
        assertTrue(schemaJson.contains("\"interruptible\":true"), "导出的能力应暴露 interruptible 属性");
    }

    private static void testProtectedTaskQueueFifoAndCooldownQueue() {
        CapabilityRegistry registry = new CapabilityRegistry();
        java.util.List<String> events = new java.util.ArrayList<>();
        int capSelect = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x0A);
        int capShoot = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x0B);

        registry.register(new Capability(
                capSelect, "fake_select", "模拟不可打断切槽", CapabilityChannel.HAND, false, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        events.add("select:start");
                        task.putState("n", 0);
                        return CapabilityResult.accepted(task.uuid(), "switching");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        int n = task.getState("n", Integer.class) + 1;
                        task.putState("n", n);
                        if (n >= 2) {
                            events.add("select:done");
                            return true;
                        }
                        return false;
                    }
                }));

        registry.register(new Capability(
                capShoot, "fake_shoot", "模拟可抢占发射（带 3 tick 冷却）", CapabilityChannel.HAND, true, true, 3,
                List.of(ParamSchema.required("id", ParamSchema.ParamType.STRING)),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        events.add("shoot:start:" + args.get("id"));
                        return CapabilityResult.accepted(task.uuid(), "shooting");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        events.add("shoot:done:" + task.args().get("id"));
                        return true;
                    }
                }));

        CapabilitySet set = new CapabilitySet("p_protect", registry);
        FakeContext ctx = new FakeContext("p_protect", set, 1L);

        // 1. 先执行不可打断的 fake_select
        set.execute(capSelect, Map.of(), ctx);
        // 2. 连发两个默认可抢占的 fake_shoot（即使没传 queue=true，也不得打断 fake_select，且出队时两发不会同 tick 互抢）
        set.execute(capShoot, Map.of("id", "1"), ctx);
        set.execute(capShoot, Map.of("id", "2"), ctx);

        for (long t = 2L; t <= 12L; t++) {
            ctx.setGameTime(t);
            set.tick(t, ctx);
        }

        assertEq(
                List.of("select:start", "select:done", "shoot:start:1", "shoot:done:1", "shoot:start:2", "shoot:done:2"),
                events,
                "不可打断任务后排队的多个任务应严格 FIFO 顺序执行且遵守冷却，不得同 tick 互抢"
        );
    }

    private static void testTickMarkedFailureRecordsFailedOutcome() {
        CapabilityRegistry registry = new CapabilityRegistry();
        int capStuckMove = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x0E);
        int capRecoverMove = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x0F);

        registry.register(new Capability(
                capStuckMove, "stuck_move", "模拟卡死后标记失败的移动", CapabilityChannel.LOCOMOTION, true, true, 0,
                List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        task.putState("n", 0);
                        return CapabilityResult.accepted(task.uuid(), "moving");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        int n = task.getState("n", Integer.class) + 1;
                        task.putState("n", n);
                        if (n >= 2) {
                            task.markFailed("移动卡死（测试）");
                            return true;
                        }
                        return false;
                    }
                }));

        registry.register(new Capability(
                capRecoverMove, "recover_move", "模拟清除失败标记后正常完成", CapabilityChannel.LOCOMOTION, true, true, 0,
                List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.accepted(task.uuid(), "moving");
                    }

                    @Override
                    public boolean tick(AvatarRuntimeContext ctx, Task task) {
                        task.markFailed("临时阻挡");
                        task.clearFailure();
                        return true;
                    }
                }));

        CapabilitySet set = new CapabilitySet("p_fail", registry);
        FakeContext ctx = new FakeContext("p_fail", set, 1L);

        set.execute(capStuckMove, Map.of(), ctx);
        ctx.setGameTime(2L);
        set.tick(2L, ctx);
        ctx.setGameTime(3L);
        set.tick(3L, ctx);

        var done1 = set.runtime().drainCompletedTasks();
        assertEq(1, done1.size(), "卡死任务结束后应写入 1 条完成记录");
        assertEq("stuck_move", done1.get(0).action(), "动作名应匹配");
        assertEq(com.angelavatar.mods.capability.CompletedTask.Outcome.FAILED, done1.get(0).outcome(),
                "标记失败后应记录为 FAILED 而非 COMPLETED");
        assertEq("移动卡死（测试）", done1.get(0).reason(), "失败原因应透传到完成记录");
        assertEq("移动卡死（测试）", set.entry(capStuckMove).orElseThrow().lastError(),
                "CapabilityEntry.lastError 应记录失败原因");

        set.execute(capRecoverMove, Map.of(), ctx);
        ctx.setGameTime(4L);
        set.tick(4L, ctx);
        var done2 = set.runtime().drainCompletedTasks();
        assertEq(1, done2.size(), "清除失败标记后应写入 1 条完成记录");
        assertEq(com.angelavatar.mods.capability.CompletedTask.Outcome.COMPLETED, done2.get(0).outcome(),
                "clearFailure() 后返回 true 应记录为 COMPLETED");
    }

    private static void testLocalAStarRepairPathAndTailAppend() {
        // 构造 24x5x15 平地网格（y=0 为地面，y=1 为行走高度）
        int minX = 0, minY = 0, minZ = 0;
        int sx = 24, sy = 5, sz = 15;
        byte[] cells = new byte[sx * sy * sz];
        for (int z = 0; z < sz; z++) {
            for (int x = 0; x < sx; x++) {
                cells[(0 * sz + z) * sx + x] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                minX, minY, minZ, sx, sy, sz, cells);
        var start = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.GridPoint(2, 1, 7);
        var goal = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.GridPoint(18, 1, 7);

        var initPath = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                grid, start.x(), start.y(), start.z(), goal.x(), goal.y(), goal.z(), 3, false);
        assertTrue(initPath.size() >= 10, "初始直线路径应有足够长度");

        // 1. 模拟假人走到第 3 步，前方 x=8, z=6..8 突然出现一面 2 格高动态墙
        var curPos = initPath.get(2);
        for (int z = 6; z <= 8; z++) {
            for (int y = 1; y <= 2; y++) {
                cells[(y * sz + z) * sx + 8] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        int brokenIdx = -1;
        for (int i = 3; i < initPath.size(); i++) {
            var p = initPath.get(i);
            if (!grid.isStandable(p.x(), p.y(), p.z())) {
                brokenIdx = i;
                break;
            }
        }
        assertTrue(brokenIdx >= 0, "应检测到动态墙阻断旧路径");

        var repaired = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.repairGridPath(
                grid, curPos, initPath, brokenIdx, goal, 3, false);
        assertTrue(!repaired.isEmpty(), "局部拼接修复应返回有效绕障路径");
        var repairedEnd = repaired.get(repaired.size() - 1);
        assertTrue(Math.hypot(repairedEnd.x() - goal.x(), repairedEnd.z() - goal.z()) <= 1.5D,
                "修复后路径末端应抵达原目标附近");
        for (var p : repaired) {
            assertTrue(grid.isStandable(p.x(), p.y(), p.z()), "修复后路径不得穿过新墙: " + p);
        }

        // 2. 目标继续移动至 (22, 1, 9)，测试尾部局部续接
        var newGoal = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.GridPoint(22, 1, 9);
        var extended = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.appendGridTail(
                grid, repaired, 0, newGoal, 3, false);
        assertTrue(!extended.isEmpty(), "尾部续接应返回有效路径");
        var extEnd = extended.get(extended.size() - 1);
        assertTrue(Math.hypot(extEnd.x() - newGoal.x(), extEnd.z() - newGoal.z()) <= 1.6D,
                "尾部续接末端应抵达新目标附近");
    }

    private static void testTaskFinishNotificationAndFollowTimeout() {
        // 1. 验证默认静默 + 自定义 opt-in 上报（核心字段不可被覆盖）
        CapabilityRegistry customReg = new CapabilityRegistry();
        int capSilent = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x0A);
        int capNotify = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x0B);

        customReg.register(new Capability(
                capSilent, "silent_task", "默认静默任务", CapabilityChannel.HAND, true, true, 0, List.of(),
                (ctx, task, args) -> CapabilityResult.success("ok")));
        customReg.register(new Capability(
                capNotify, "notify_task", "显式开启结束上报的任务", CapabilityChannel.HAND, true, true, 0, List.of(),
                new CapabilityHandler() {
                    @Override
                    public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
                        return CapabilityResult.success("ok");
                    }

                    @Override
                    public boolean shouldNotifyOnFinish(Task task, com.angelavatar.mods.capability.CompletedTask completedTask) {
                        return completedTask.outcome() == com.angelavatar.mods.capability.CompletedTask.Outcome.COMPLETED;
                    }

                    @Override
                    public Map<String, Object> buildFinishEventData(AvatarRuntimeContext ctx, Task task,
                                                                    com.angelavatar.mods.capability.CompletedTask completedTask) {
                        return Map.of("action", "should_not_override", "detail", "done_ok");
                    }
                }));

        CapabilitySet customSet = new CapabilitySet("p_notify", customReg);
        java.util.List<Map<String, Object>> customEvents = new java.util.ArrayList<>();
        customSet.setTaskFinishListener((pid, completed, data) -> customEvents.add(data));
        FakeContext customCtx = new FakeContext("p_notify", customSet, 10L);

        customSet.execute(capSilent, Map.of(), customCtx);
        assertEq(false, customEvents.removeFirst().get("notify"), "普通完成只缓存");

        customSet.execute(capNotify, Map.of(), customCtx);
        assertEq(1, customEvents.size(), "声明 shouldNotifyOnFinish=true 的能力应触发 1 次通知");
        assertEq("notify_task", customEvents.get(0).get("action"), "核心字段 action 不应被扩展数据覆盖");
        assertEq("completed", customEvents.get(0).get("status"), "状态字段应为小写 completed");
        assertEq("done_ok", customEvents.get(0).get("detail"), "应保留处理器附加的扩展字段");

        // 2. 验证内置 follow：duration_ticks 到期 到期上报，手动取消静默
        CapabilityRegistry builtinReg = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(builtinReg);
        CapabilitySet followSet = new CapabilitySet("p_follow", builtinReg);
        java.util.List<Map<String, Object>> followEvents = new java.util.ArrayList<>();
        followSet.setTaskFinishListener((pid, completed, data) -> followEvents.add(data));
        FakeContext followCtx = new FakeContext("p_follow", followSet, 100L);

        // 2a. duration_ticks 自然到期 -> 触发上报
        followSet.executeByAction("follow", Map.of("target", "Steve", "duration_ticks", 20), followCtx);
        followCtx.setGameTime(119L);
        followSet.tick(119L, followCtx);
        assertEq(0, followEvents.size(), "follow 未到 duration_ticks 前不应触发结束通知");
        followCtx.setGameTime(120L);
        followSet.tick(120L, followCtx);
        assertEq(1, followEvents.size(), "follow duration_ticks 自然到期应触发 1 次结束通知");
        Map<String, Object> ev1 = followEvents.get(0);
        assertEq("follow", ev1.get("action"), "事件 action 应为 follow");
        assertEq("completed", ev1.get("status"), "duration_ticks 到期状态应为 completed");
        assertEq("timeout", ev1.get("finish_cause"), "finish_cause 应为 timeout");
        assertEq("Steve", ev1.get("target"), "应附带跟随目标名 Steve");
        assertEq(20, ev1.get("duration_ticks"), "应附带 duration_ticks");
        assertTrue(String.valueOf(ev1.get("text")).contains("Steve"), "text 摘要应包含目标名");

        followCtx.setGameTime(300L);
        followSet.executeByAction("follow", Map.of("target", "Herobrine"), followCtx);
        followSet.stopByAction("follow", followCtx);
        assertEq(2, followEvents.size(), "手动取消也应记录");
        assertEq(false, followEvents.getLast().get("notify"), "手动取消静默");
        assertEq("cancelled", followEvents.getLast().get("status"), "中断状态");
        assertTrue(!followEvents.getLast().containsKey("finish_cause"), "取消不可冒充跟随超时");
    }

    private static void testMoveCoordModeAndStandHeightResolution() {
        // 1. 验证站立高度自动解析：完整方块、半砖、农田、脚部空气坐标、悬空坐标
        assertEq(65.0D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.computeStandY(
                64, 1.0D, true, 0.0D, false, 64.0D), "完整地面方块站立高度应为 y+1.0");
        assertEq(64.5D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.computeStandY(
                64, 0.5D, true, 0.0D, false, 64.0D), "下半砖站立高度应为 y+0.5");
        assertEq(64.9375D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.computeStandY(
                64, 0.9375D, true, 0.0D, false, 64.0D), "农田站立高度应为 y+0.9375");
        assertEq(65.0D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.computeStandY(
                65, 0.0D, false, 1.0D, true, 65.0D), "脚部空气坐标应兼容下方方块顶面");
        assertEq(128.5D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.computeStandY(
                128, 0.0D, false, 0.0D, false, 128.5D), "悬空无支撑坐标不得向下吸附");

        // 1b. 验证接地坐标居中（地面方块与脚部空气坐标均居中，悬空不居中）
        assertEq(100.5D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolveGroundAxis(100.0D, 100, true),
                "接地整数坐标（含脚部空气坐标）应居中至 +0.5");
        assertEq(100.25D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolveGroundAxis(100.25D, 100, true),
                "小数坐标应保持原样不强行覆盖");
        assertEq(100.0D, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolveGroundAxis(100.0D, 100, false),
                "悬空无支撑坐标不得居中");

        // 1c. 验证半砖/农田/地毯 A* 目标格提升（避免 BlockPos.containing 落回 CELL_SOLID 断链）
        assertEq(64, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolvePathfindGoalY(63, true, false, true),
                "半砖/农田/地毯等非完整实心方块顶面（63.5→63）应提升为 y=64 空气站立格");
        assertEq(64, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolvePathfindGoalY(64, false, false, true),
                "完整方块顶面（64.0→64 空气）保持 y=64 不重复提升");
        assertEq(63, com.angelavatar.mods.capability.modules.LocomotionCapabilities.resolvePathfindGoalY(63, true, true, true),
                "可攀爬方块（梯子/藤蔓）保持原格不提升");

        // 1d. 验证 G2 原地跳跃/下落振荡不得清零 stuck（仅水平位移、爬梯/游泳或落地高度实质变化算进展）
        assertTrue(!com.angelavatar.mods.capability.modules.LocomotionCapabilities.hasMoveProgressed(
                0.0D, 0.42D, 0.0D, false, 64.42D, 64.0D, false),
                "普通原地起跳（无水平位移）不得算作移动进展");
        assertTrue(!com.angelavatar.mods.capability.modules.LocomotionCapabilities.hasMoveProgressed(
                0.0D, -0.35D, 0.0D, false, 64.0D, 64.0D, true),
                "原地跳回同一高度落地不得算作移动进展");
        assertTrue(com.angelavatar.mods.capability.modules.LocomotionCapabilities.hasMoveProgressed(
                0.1D, 0.42D, 0.0D, false, 64.42D, 64.0D, false),
                "带水平推进的起跳应算作移动进展");
        assertTrue(com.angelavatar.mods.capability.modules.LocomotionCapabilities.hasMoveProgressed(
                0.0D, 0.2D, 0.0D, true, 64.2D, 64.0D, false),
                "爬梯子/水中上浮垂直位移应算作移动进展");
        assertTrue(com.angelavatar.mods.capability.modules.LocomotionCapabilities.hasMoveProgressed(
                0.0D, -0.05D, 0.0D, false, 65.0D, 64.0D, true),
                "落地高度相对上次落地实质提升（如跨上 1 格台阶）应算作移动进展");

        // 2. 验证到达判定：ground 精准模式 vs fuzzy 模糊模式
        double tx = 10.5D, ty = 65.0D, tz = 20.5D;
        assertTrue(com.angelavatar.mods.capability.modules.LocomotionCapabilities.isTargetReached(
                10.6D, 65.0D, 20.4D, tx, ty, tz, false, 2.0D),
                "ground 模式精准落脚应判到达");
        assertTrue(!com.angelavatar.mods.capability.modules.LocomotionCapabilities.isTargetReached(
                10.5D, 64.0D, 20.5D, tx, ty, tz, false, 2.0D),
                "ground 模式正下方 1 格隔层不得误判到达");
        assertTrue(!com.angelavatar.mods.capability.modules.LocomotionCapabilities.isTargetReached(
                10.5D, 57.5D, 20.5D, tx, ty, tz, false, 2.0D),
                "ground 模式正下方高空石盒不得误判到达");
        assertTrue(com.angelavatar.mods.capability.modules.LocomotionCapabilities.isTargetReached(
                12.0D, 65.5D, 21.5D, tx, ty, tz, true, 2.5D),
                "fuzzy 模式 3D 距离在 tolerance 内应判到达");
        assertTrue(!com.angelavatar.mods.capability.modules.LocomotionCapabilities.isTargetReached(
                10.5D, 70.0D, 20.5D, tx, ty, tz, true, 2.5D),
                "fuzzy 模式垂直超出 tolerance 不得判到达");

        // 3. 验证 move 参数 schema 校验（coord_mode / tolerance）
        CapabilityRegistry reg = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(reg);
        CapabilitySet set = new CapabilitySet("p_move_mode", reg);
        FakeContext ctx = new FakeContext("p_move_mode", set, 1L);
        var resGround = set.executeByAction("move", Map.of("x", 10, "y", 64, "z", 20), ctx);
        assertEq(CapabilityResult.Status.ACCEPTED, resGround.status(), "move 默认 ground 应被接受");
        var resFuzzy = set.executeByAction("move",
                Map.of("x", 10, "y", 64, "z", 20, "coord_mode", "fuzzy", "tolerance", 3.5D), ctx);
        assertEq(CapabilityResult.Status.ACCEPTED, resFuzzy.status(), "move fuzzy + tolerance 应被接受");
        assertTrue(resFuzzy.message().contains("模糊移动"), "fuzzy 反馈文案应标明模糊移动");
        var resInvalid = set.executeByAction("move",
                Map.of("x", 10, "y", 64, "z", 20, "coord_mode", "invalid_mode"), ctx);
        assertEq(CapabilityResult.Status.REJECTED, resInvalid.status(), "非法 coord_mode 应被拒绝");
    }

    private static void testLocalAStarDirectConnectAndTopLayerBounds() {
        // 1. 验证 canStepDirectlyInGrid 防止对角切墙与切岩浆
        int sx = 5, sy = 5, sz = 5;
        byte[] cells = new byte[sx * sy * sz];
        for (int z = 0; z < sz; z++) {
            for (int x = 0; x < sx; x++) {
                cells[(0 * sz + z) * sx + x] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var grid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                0, 0, 0, sx, sy, sz, cells);
        assertTrue(com.angelavatar.mods.capability.modules.LocalAStarPathfinder.canStepDirectlyInGrid(
                grid, 1, 1, 1, 2, 1, 2), "两侧开放时对角直连应合法");
        // 在侧格 (2, 1, 1) 放岩浆（CELL_DANGER）
        cells[(1 * sz + 1) * sx + 2] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_DANGER;
        assertTrue(!com.angelavatar.mods.capability.modules.LocalAStarPathfinder.canStepDirectlyInGrid(
                grid, 1, 1, 1, 2, 1, 2), "侧格为岩浆时对角直连应被拒绝");
        // 改为实心墙
        cells[(1 * sz + 1) * sx + 2] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
        assertTrue(!com.angelavatar.mods.capability.modules.LocalAStarPathfinder.canStepDirectlyInGrid(
                grid, 1, 1, 1, 2, 1, 2), "侧格为实心方块时对角直连应被拒绝");
        // 斜向下/斜向上对角步均应被拒绝（禁止切角）
        cells[(1 * sz + 1) * sx + 2] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_OPEN;
        assertTrue(!com.angelavatar.mods.capability.modules.LocalAStarPathfinder.canStepDirectlyInGrid(
                grid, 1, 2, 1, 2, 1, 2), "斜向下对角直连（dx=1,dz=1,dy=-1）应被拒绝");
        assertTrue(!com.angelavatar.mods.capability.modules.LocalAStarPathfinder.canStepDirectlyInGrid(
                grid, 1, 1, 1, 2, 2, 2), "斜向上对角直连（dx=1,dz=1,dy=1）应被拒绝");

        // 2. 验证最高建筑层（y=319 及上方天空头顶层 y=320..321）可正常入网格并寻路
        int topMinY = 317;
        byte[] topCells = new byte[5 * 5 * 5]; // y=317, 318, 319, 320, 321
        for (int z = 0; z < 5; z++) {
            for (int x = 0; x < 5; x++) {
                // y=318 为平台方块，假人站在 y=319（getMaxY()），头顶在 y=320（天空层）
                topCells[(1 * 5 + z) * 5 + x] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var topGrid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                0, topMinY, 0, 5, 5, 5, topCells);
        assertTrue(topGrid.inBounds(1, 319, 1) && topGrid.inBounds(1, 320, 1), "y=319 及头顶层 y=320 应在顶层快照网格范围内");
        var topPath = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                topGrid, 1, 319, 1, 3, 319, 3, 3, false);
        assertTrue(!topPath.isEmpty(), "站在最高层 y=319 时应能正常规划路径");

        // 3. 验证邻近仙人掌（CELL_DANGER）缓冲代价：优先离仙人掌保持 1 格安全距离绕行
        int cx = 7, cy = 4, cz = 7;
        byte[] cactusCells = new byte[cx * cy * cz];
        for (int z = 0; z < cz; z++) {
            for (int x = 0; x < cx; x++) {
                cactusCells[(0 * cz + z) * cx + x] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_SOLID;
            }
        }
        // 在 (3, 1, 3) 放仙人掌
        cactusCells[(1 * cz + 3) * cx + 3] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_DANGER;
        cactusCells[(2 * cz + 3) * cx + 3] = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.CELL_DANGER;
        var cactusGrid = new com.angelavatar.mods.capability.modules.LocalAStarPathfinder.VoxelGrid(
                0, 0, 0, cx, cy, cz, cactusCells);
        var cactusPath = com.angelavatar.mods.capability.modules.LocalAStarPathfinder.findGridPath(
                cactusGrid, 1, 1, 3, 5, 1, 3, 3, false);
        assertTrue(!cactusPath.isEmpty(), "仙人掌障碍应能规划出绕行路径");
        for (var pt : cactusPath) {
            boolean touchesCactus = Math.abs(pt.x() - 3) + Math.abs(pt.z() - 3) <= 1;
            assertTrue(!touchesCactus, "开阔地绕行仙人掌应保持至少 1 格安全缓冲，不应贴边经过 " + pt);
        }
    }

    /** P03/P04/P05：NaN/Infinity/INT 溢出、len: 生效、未知键与调度参数白名单。 */
    private static void testParamSchemaHardening() {
        List<ParamSchema> schemas = List.of(
                ParamSchema.required("x", ParamSchema.ParamType.FLOAT, "-30000000..30000000"),
                ParamSchema.optional("ticks", ParamSchema.ParamType.INT, 20, "1..72000"),
                ParamSchema.required("text", ParamSchema.ParamType.STRING, "len:1..500"),
                ParamSchema.optional("note", ParamSchema.ParamType.STRING, "")
        );

        // P03：非有限浮点与 INT 溢出
        for (String bad : List.of("NaN", "Infinity", "-Infinity", "1e400")) {
            assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", bad, "text", "hi")),
                    IllegalArgumentException.class, "非有限 x 应被拒绝: " + bad);
        }
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", "ticks", "99999999999")),
                IllegalArgumentException.class, "INT 溢出应被拒绝");
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", Double.NaN, "text", "hi")),
                IllegalArgumentException.class, "Number 形态的 NaN 应被拒绝");

        // P04：len: 生效（按 code point 计，中文算 1 个）
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "A".repeat(501))),
                IllegalArgumentException.class, "超长 text 应被拒绝");
        assertEq("A".repeat(500),
                ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "A".repeat(500))).get("text"),
                "边界内 text 应放行");
        assertEq("中".repeat(100),
                ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "中".repeat(100))).get("text"),
                "中文按 code point 计长度");
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "")),
                IllegalArgumentException.class, "len:1..500 应拒绝空串");

        // P05：未知键必须拒绝，调度键白名单强类型/范围
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", "foo", "bar")),
                IllegalArgumentException.class, "未知参数应被拒绝");
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", "queue", "maybe")),
                IllegalArgumentException.class, "queue 非布尔应被拒绝");
        for (String key : List.of("start_time", "end_time", "timeout_ticks")) {
            assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", key, 40)),
                    IllegalArgumentException.class, "不再支持 " + key);
        }
        var norm = ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", "queue", "true"));
        assertEq(Boolean.TRUE, norm.get("queue"), "queue 应规范化为 Boolean");

        // STRING 未声明 len: 时也有兜底上限
        assertThrows(() -> ParamSchema.validateAndNormalize(schemas, Map.of("x", "1", "text", "hi", "note", "n".repeat(1025))),
                IllegalArgumentException.class, "未声明 len 的 STRING 也应受兜底上限约束");

        // toJsonSchema 应把 len: 导出为 minLength/maxLength
        Map<String, Object> json = schemas.get(2).toJsonSchema();
        assertEq(1, json.get("minLength"), "toJsonSchema 应输出 minLength");
        assertEq(500, json.get("maxLength"), "toJsonSchema 应输出 maxLength");
    }

    /** limits.yml：默认值与解析/回落（距离单位=格，时长单位=tick）。 */
    private static void testLimitConfigDefaultsAndParse() {
        var d = com.angelavatar.mods.config.LimitConfig.DEFAULTS;
        assertEq(256.0, d.moveMaxDistanceBlocks(), "默认 move 距离");
        assertEq(64.0, d.followMaxDistanceBlocks(), "默认 follow 距离");
        assertEq(32.0, d.lookAtMaxDistanceBlocks(), "默认 look_at 距离");
        assertEq(4.5, d.dropItemMaxDistanceBlocks(), "默认 drop_item 距离");
        assertEq(6000, d.maxMovementTaskTicks(), "默认移动任务时长");
        assertEq(0, d.sayRateLimitMaxMessages(), "say 限速默认关闭");
        assertEq(600, d.lookAtTrackMaxTicks(), "默认 track 时长");
        assertEq(20, d.queryBlocksCooldownTicks(), "默认 query_blocks 冷却");

        var parsed = com.angelavatar.mods.config.LimitConfig.fromMap(Map.of(
                "move_max_distance_blocks", 10,
                "say_rate_limit_max_messages", 5,
                "query_blocks_cooldown_ticks", 0,
                "look_at_track_max_ticks", 100));
        assertEq(10.0, parsed.moveMaxDistanceBlocks(), "解析 move");
        assertEq(5, parsed.sayRateLimitMaxMessages(), "解析 say 限速");
        assertEq(0, parsed.queryBlocksCooldownTicks(), "解析 query_blocks 冷却 0");
        assertEq(100, parsed.lookAtTrackMaxTicks(), "解析 track 上限");

        var bad = com.angelavatar.mods.config.LimitConfig.fromMap(Map.of(
                "move_max_distance_blocks", -1, "max_movement_task_ticks", 0));
        assertEq(256.0, bad.moveMaxDistanceBlocks(), "非法距离回落默认");
        assertEq(6000, bad.maxMovementTaskTicks(), "非法时长回落默认");
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " | expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void assertThrows(Runnable runnable, Class<? extends Throwable> expected, String msg) {
        try {
            runnable.run();
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                return;
            }
            throw new AssertionError(msg + " | 抛出异常类型不符: " + t.getClass().getName(), t);
        }
        throw new AssertionError(msg + " | 未抛出预期异常 " + expected.getSimpleName());
    }
}
