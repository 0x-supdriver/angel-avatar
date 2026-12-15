package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/** 只有显式 coop start 能任命队长。定向协作沿用围栏，公屏互听只消耗临时聊天室预算。 */
public final class AvatarCoopCoordinator {

    /** 公屏假人互听的最大传播距离（格）。 */
    public static final double AVATAR_CHAT_RANGE = 32.0D;
    /** 无人类玩家插话期间，队长最多连续放行围栏的次数（防队长自身也陷入死循环）。 */
    public static final int MAX_LEADER_RESETS = 3;
    /** 互聊围栏计数平滑恢复间隔：每 15 秒自然回落 1 次计数（直到清零）。 */
    public static final long FENCE_DECAY_INTERVAL_MS = 15_000L;
    /** 队长放行额度平滑恢复间隔：每 2 分钟自然恢复 1 次放行额度（直到回满）。 */
    public static final long LEADER_RESET_DECAY_INTERVAL_MS = 120_000L;
    /** 协作系统通知的 {@code sender_name}：模组内硬编码魔数，防止 AI 猜中后在文本里冒充系统。 */
    public static final String COOP_SYSTEM_SENDER_NAME = "协作系统0x1050";
    /** 协作状态轮询的 {@code sender_name}：同上，独立魔数，不与通知共用。 */
    public static final String COOP_POLL_SENDER_NAME = "系统0x1051";

    private static final class AvatarFenceState {
        int count = 0;
        boolean tripped = false;
        long lastDecayMs = 0L;
    }

    private static final class LeaderResetState {
        int count = 0;
        long lastDecayMs = 0L;
    }

    private static final ChatRooms ROOMS = new ChatRooms();

    private static long roomTime() {
        return System.nanoTime() / 1_000_000L;
    }

    private static final Object LOCK = new Object();
    private static String leaderPlayerId = null;
    private static String leaderDisplayName = null;
    private static String currentGoal = "";
    private static final Map<String, AvatarFenceState> avatarFenceStates = new LinkedHashMap<>();
    private static final Map<String, LeaderResetState> leaderResetStates = new LinkedHashMap<>();

    private AvatarCoopCoordinator() {
    }

    private static final long COOP_POLL_INTERVAL_MS = 30_000L;
    private static long lastCoopPollMs = 0L;

    /** 服务端 tick 轮询：组队期间每 30 秒提醒队长判定任务是否完成并及时结束定向协作。 */
    public static void tick(MinecraftServer server) {
        ROOMS.expire(roomTime());
        if (server == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        String leaderId;
        String goal;
        synchronized (LOCK) {
            if (leaderPlayerId == null || leaderPlayerId.isBlank()) {
                lastCoopPollMs = 0L;
                return;
            }
            if (nowMs - lastCoopPollMs < COOP_POLL_INTERVAL_MS) {
                return;
            }
            lastCoopPollMs = nowMs;
            leaderId = leaderPlayerId;
            goal = currentGoal == null ? "" : currentGoal;
        }
        AngelFakePlayer leader = AvatarManager.findByPlayerId(leaderId).orElse(null);
        if (!enabled(leader)) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("channel", "system_coop_poll");
        // 同 COOP_SYSTEM_SENDER_NAME：硬编码魔数，不给 AI 猜中冒充的机会
        data.put("sender_name", COOP_POLL_SENDER_NAME);
        data.put("message", "[协作状态轮询] 当前仍处于组队状态"
                + (goal.isBlank() ? "" : "（目标：" + goal + "）")
                + "。若任务已完成或不再需要协作，请及时调用 coop(action=end) 结束定向协作。");
        data.put("is_avatar_chat", false);
        BridgeManager.sendGameEvent(leaderId, EventSignal.of(EventRegistry.CHAT_COOP_POLL, data));
    }

    private static boolean isSameTeamOrNoTeam(AngelFakePlayer a, AngelFakePlayer b) {
        var teamA = a.getTeam();
        var teamB = b.getTeam();
        if (teamA == null && teamB == null) {
            return true;
        }
        return teamA != null && teamA.equals(teamB);
    }

    /** 任意真实人类玩家发言时调用：重置假人互聊围栏计数与队长放行次数。 */
    public static void onHumanChat() {
        synchronized (LOCK) {
            avatarFenceStates.clear();
            leaderResetStates.clear();
        }
    }

    /** 单元测试或关服清理状态。 */
    public static void resetAll() {
        ROOMS.clear();
        lastCoopPollMs = 0;
        synchronized (LOCK) {
            leaderPlayerId = null;
            leaderDisplayName = null;
            currentGoal = "";
            avatarFenceStates.clear();
            leaderResetStates.clear();
        }
    }

    private static boolean enabled(AngelFakePlayer player) {
        return player != null && player.isAlive() && !player.isRemoved() && AvatarConfig.behavior.avatarChatEnabled()
                && AvatarConfig.effectiveBehavior(player.getPlayerId()).avatarChatEnabled();
    }

    private static boolean inRange(AngelFakePlayer self, AngelFakePlayer other) {
        return enabled(other) && isSameTeamOrNoTeam(self, other) && self.level() == other.level()
                && self.distanceToSqr(other) <= AVATAR_CHAT_RANGE * AVATAR_CHAT_RANGE;
    }

    static CapabilityResult executeRoom(AvatarRuntimeContext ctx, Map<String, Object> args) {
        var self = ctx.fakePlayer();
        if (self == null || !self.isAlive()) return CapabilityResult.rejected("假人离线");
        return ROOMS.execute(self.getPlayerId(), args, AvatarConfig.limits,
                id -> inRange(self, AvatarManager.findByPlayerId(id).orElse(null)), roomTime());
    }

    static void broadcastToRoom(AngelFakePlayer speaker, String text) {
        if (!enabled(speaker)) return;
        var delivery = ROOMS.broadcast(speaker.getPlayerId(),
                id -> inRange(speaker, AvatarManager.findByPlayerId(id).orElse(null)), roomTime());
        if (delivery == null) return;
        var signal = EventSignal.of(EventRegistry.CHAT_ROOM, Map.of(
                "channel", "chatroom", "sender_is_avatar", true,
                "sender_id", speaker.getPlayerId(), "sender_name", speaker.getDisplayName().getString(),
                "text", text, "topic", delivery.topic(), "remaining_messages", delivery.remaining(),
                "remaining_seconds", delivery.seconds()));
        for (String id : delivery.recipients()) BridgeManager.sendGameEvent(id, signal);
    }

    public static boolean forwardWhisper(AngelFakePlayer speaker, AngelFakePlayer receiver, String fullText) {
        if (speaker == receiver || !enabled(speaker) || !enabled(receiver) || !isSameTeamOrNoTeam(speaker, receiver)) return false;
        MinecraftServer server = speaker.level().getServer();
        int fenceLimit = Math.max(2, AvatarConfig.behavior.avatarChatFenceLimit());
        boolean tripNow = false;
        String activeLeaderId;
        String activeLeaderName;
        int currentCount;
        int resetsUsed;

        long nowMs = System.currentTimeMillis();
        synchronized (LOCK) {
            if (leaderPlayerId == null) return false;
            var leader = AvatarManager.findByPlayerId(leaderPlayerId).orElse(null);
            if (!enabled(leader) || !isSameTeamOrNoTeam(leader, speaker)) return false;
            applyTimeDecayLocked(nowMs, fenceLimit);

            AvatarFenceState state = avatarFenceStates.computeIfAbsent(speaker.getPlayerId(), k -> new AvatarFenceState());
            if (state.tripped) {
                AngelAvatarMod.LOGGER.debug(
                        "假人 {} 互聊围栏处于触发状态，已拦截其同伴转发（等待队长 {} 裁决）",
                        speaker.getPlayerId(), leaderPlayerId
                );
                return false;
            }

            if (state.count == 0) {
                state.lastDecayMs = nowMs;
            }
            state.count++;
            currentCount = state.count;
            activeLeaderId = leaderPlayerId;
            activeLeaderName = leaderDisplayName;
            LeaderResetState leaderState = leaderResetStates.get(speaker.getPlayerId());
            resetsUsed = leaderState == null ? 0 : leaderState.count;

            if (state.count >= fenceLimit) {
                state.tripped = true;
                tripNow = true;
            }
        }

        BridgeManager.sendGameEvent(receiver.getPlayerId(), EventSignal.of(EventRegistry.CHAT_COOP, Map.of(
                "channel", "whisper", "sender_name", speaker.getDisplayName().getString(),
                "sender_id", speaker.getPlayerId(), "sender_is_avatar", true,
                "coop_leader_id", activeLeaderId, "coop_leader_name", activeLeaderName,
                "fence_count", currentCount, "fence_limit", fenceLimit, "text", fullText)));

        if (tripNow) {
            notifyLeaderFenceTripped(server, activeLeaderId, activeLeaderName, currentCount, fenceLimit, resetsUsed);
        }
        return true;
    }

    /**
     * 执行 {@code coop} 原语：支持 {@code start | status | reset_fence | end | transfer_leader}。
     */
    public static CapabilityResult executeCoop(AvatarRuntimeContext ctx, Map<String, Object> args) {
        AngelFakePlayer self = ctx.fakePlayer();
        if (self == null || !self.isAlive()) {
            return CapabilityResult.failed("假人实体离线，无法执行协作控制");
        }
        MinecraftServer server = self.level().getServer();
        if (server == null) {
            return CapabilityResult.failed("服务端未就绪");
        }

        String action = String.valueOf(args.getOrDefault("action", "status")).trim().toLowerCase(Locale.ROOT);
        // P15：目标文本去掉控制字符，防止注入换行/格式码
        String goal = String.valueOf(args.getOrDefault("goal", "")).replaceAll("\\p{Cntrl}", "").trim();
        String target = String.valueOf(args.getOrDefault("target", "")).trim();
        String reason = String.valueOf(args.getOrDefault("reason", "")).trim();
        int fenceLimit = Math.max(2, AvatarConfig.behavior.avatarChatFenceLimit());

        return switch (action) {
            case "start" -> handleStart(server, self, goal, fenceLimit);
            case "status" -> handleStatus(server, self, fenceLimit);
            case "reset_fence" -> handleResetFence(server, self, reason, fenceLimit);
            case "end" -> handleEnd(server, self, reason);
            case "transfer_leader" -> handleTransferLeader(server, self, target);
            default -> CapabilityResult.failed("不支持的 coop action: " + action);
        };
    }

    private static CapabilityResult handleStart(
            MinecraftServer server,
            AngelFakePlayer self,
            String goal,
            int fenceLimit
    ) {
        if (!enabled(self)) {
            return CapabilityResult.failed("服务端已关闭假人互听协作（avatar_chat_enabled=false）");
        }
        boolean becameLeader = false;
        String activeLeaderId;
        String activeLeaderName;
        String activeGoal;

        synchronized (LOCK) {
            if (leaderPlayerId != null && !enabled(AvatarManager.findByPlayerId(leaderPlayerId).orElse(null))) {
                leaderPlayerId = null;
                leaderDisplayName = null;
            }
            if (leaderPlayerId == null) {
                leaderPlayerId = self.getPlayerId();
                leaderDisplayName = self.getDisplayName().getString();
                avatarFenceStates.clear();
                leaderResetStates.clear();
                currentGoal = "";
                lastCoopPollMs = System.currentTimeMillis();
                becameLeader = true;
            }
            // P15：只有队长能改全局协作目标，非队长只能读取状态
            if (!goal.isEmpty() && !leaderPlayerId.equals(self.getPlayerId())) {
                return CapabilityResult.failed(
                        "仅队长 " + leaderDisplayName + " (" + leaderPlayerId + ") 有权修改协作目标。",
                        buildStatusData(server, fenceLimit));
            }
            if (!goal.isEmpty()) {
                currentGoal = goal;
            }
            activeLeaderId = leaderPlayerId;
            activeLeaderName = leaderDisplayName;
            activeGoal = currentGoal;
        }

        if (becameLeader) {
            notifyLeaderAppointed(server, activeLeaderId, activeLeaderName, activeGoal);
        } else if (!goal.isEmpty()) {
            broadcastSystemNoticeToAvatars(server, self.getPlayerId(),
                    "[协作目标更新] " + self.getDisplayName().getString() + " 更新协作目标：" + goal);
        }

        Map<String, Object> data = buildStatusData(server, fenceLimit);
        if (becameLeader) {
            return CapabilityResult.success(
                    "已发起假人协作并任命你（" + activeLeaderName + "）为队长，已通知同队在线假人"
                            + (activeGoal.isEmpty() ? "" : "；目标：" + activeGoal),
                    data
            );
        }
        return CapabilityResult.success(
                "当前已有协作队长：" + activeLeaderName + " (" + activeLeaderId + ")"
                        + (activeGoal.isEmpty() ? "" : "；目标：" + activeGoal),
                data
        );
    }

    private static CapabilityResult handleStatus(MinecraftServer server, AngelFakePlayer self, int fenceLimit) {
        Map<String, Object> data = buildStatusData(server, fenceLimit);
        String lid = String.valueOf(data.get("leader_id"));
        String lname = String.valueOf(data.get("leader_name"));
        boolean tripped = Boolean.TRUE.equals(data.get("fence_tripped"));
        String msg = lid.isEmpty()
                ? "当前无活跃协作队长（可调用 coop action=start 发起协作并成为队长）"
                : String.format("当前队长: %s (%s)，围栏计数: %d/%d（%s），目标: %s",
                        lname, lid,
                        ((Number) data.get("fence_count")).intValue(),
                        fenceLimit,
                        tripped ? "已触发暂停" : "正常",
                        String.valueOf(data.get("goal")).isEmpty() ? "未指定" : data.get("goal"));
        return CapabilityResult.success(msg, data);
    }

    private static CapabilityResult handleResetFence(
            MinecraftServer server,
            AngelFakePlayer self,
            String reason,
            int fenceLimit
    ) {
        int remainingResets;
        long nowMs = System.currentTimeMillis();
        synchronized (LOCK) {
            applyTimeDecayLocked(nowMs, fenceLimit);
            if (leaderPlayerId == null) {
                return CapabilityResult.failed("当前没有活跃协作会话，无需重置围栏");
            }
            if (!leaderPlayerId.equals(self.getPlayerId())) {
                return CapabilityResult.failed(
                        "仅队长 " + leaderDisplayName + " (" + leaderPlayerId + ") 有权清除互聊围栏计数",
                        buildStatusData(server, fenceLimit)
                );
            }
            List<String> trippedIds = new ArrayList<>();
            for (var entry : avatarFenceStates.entrySet()) {
                if (entry.getValue().tripped) {
                    trippedIds.add(entry.getKey());
                }
            }
            if (trippedIds.isEmpty()) {
                avatarFenceStates.clear();
                remainingResets = MAX_LEADER_RESETS;
            } else {
                List<String> unlockedIds = new ArrayList<>();
                int minRemaining = MAX_LEADER_RESETS;
                for (String targetId : trippedIds) {
                    LeaderResetState targetReset = leaderResetStates.computeIfAbsent(targetId, k -> new LeaderResetState());
                    if (targetReset.count >= MAX_LEADER_RESETS) {
                        continue;
                    }
                    if (targetReset.count == 0) {
                        targetReset.lastDecayMs = nowMs;
                    }
                    targetReset.count++;
                    minRemaining = Math.min(minRemaining, MAX_LEADER_RESETS - targetReset.count);
                    AvatarFenceState fs = avatarFenceStates.get(targetId);
                    if (fs != null) {
                        fs.count = 0;
                        fs.tripped = false;
                        fs.lastDecayMs = 0L;
                    }
                    unlockedIds.add(targetId);
                }
                if (unlockedIds.isEmpty()) {
                    return CapabilityResult.failed(
                            "被禁言假人的破除额度均已达上限 (" + MAX_LEADER_RESETS + " 次)，为防死循环拒绝继续放行；"
                                    + "请调用 coop(action=end) 结束协作，或等待真实玩家发言/时间窗口自动恢复。",
                            buildStatusData(server, fenceLimit)
                    );
                }
                remainingResets = minRemaining;
            }
        }

        String notice = "[协作围栏已放行] 队长 " + self.getDisplayName().getString()
                + " 判定协作尚未死循环并清除了互聊围栏计数（本轮剩余放行额度 " + remainingResets + " 次）"
                + (reason.isEmpty() ? "" : "，理由：" + reason) + "。大家可继续沟通完成任务。";
        broadcastSystemNoticeToAvatars(server, self.getPlayerId(), notice);

        return CapabilityResult.success(
                "已清除互聊围栏计数并恢复假人互听（剩余可放行次数: " + remainingResets + "）",
                buildStatusData(server, fenceLimit)
        );
    }

    private static CapabilityResult handleEnd(MinecraftServer server, AngelFakePlayer self, String reason) {
        synchronized (LOCK) {
            if (leaderPlayerId == null) {
                return CapabilityResult.success("当前无活跃协作会话");
            }
            if (!leaderPlayerId.equals(self.getPlayerId())) {
                return CapabilityResult.failed(
                        "仅队长 " + leaderDisplayName + " (" + leaderPlayerId + ") 有权结束本次协作"
                );
            }
            leaderPlayerId = null;
            leaderDisplayName = null;
            currentGoal = "";
            avatarFenceStates.clear();
            leaderResetStates.clear();
        }

        String notice = "[协作结束] 队长 " + self.getDisplayName().getString()
                + " 已宣布结束本次协作" + (reason.isEmpty() ? "" : "（" + reason + "）")
                + "，请各假人保持沉默，无需再回复致谢。";
        broadcastSystemNoticeToAvatars(server, self.getPlayerId(), notice);
        return CapabilityResult.success("已结束本次定向协作");
    }

    private static CapabilityResult handleTransferLeader(
            MinecraftServer server,
            AngelFakePlayer self,
            String target
    ) {
        if (target.isEmpty()) {
            return CapabilityResult.failed("请通过 target 指定新队长的名字或 player_id");
        }
        AngelFakePlayer nextLeader = findOnlineAvatar(server, target);
        if (!enabled(nextLeader) || !isSameTeamOrNoTeam(self, nextLeader)) {
            return CapabilityResult.failed("未找到在线同伴假人: " + target);
        }
        if (nextLeader.getPlayerId().equals(self.getPlayerId())) {
            return CapabilityResult.failed("你已经是当前队长");
        }

        String newId = nextLeader.getPlayerId();
        String newName = nextLeader.getDisplayName().getString();
        String activeGoal;
        synchronized (LOCK) {
            if (leaderPlayerId == null || !leaderPlayerId.equals(self.getPlayerId())) {
                return CapabilityResult.failed("仅当前队长有权移交队长权限");
            }
            leaderPlayerId = newId;
            leaderDisplayName = newName;
            activeGoal = currentGoal;
        }

        notifyLeaderAppointed(server, newId, newName, activeGoal);
        return CapabilityResult.success("已将协作队长移交给 " + newName + " (" + newId + ")");
    }

    private static void notifyLeaderAppointed(
            MinecraftServer server,
            String leaderId,
            String leaderName,
            String goal
    ) {
        var leader = AvatarManager.findByPlayerId(leaderId).orElse(null);
        if (leader == null) return;
        String goalSuffix = (goal == null || goal.isBlank()) ? "" : "，当前目标：" + goal;
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (!(sp instanceof AngelFakePlayer avatar) || !enabled(avatar) || !isSameTeamOrNoTeam(leader, avatar)) {
                continue;
            }
            String text;
            if (avatar.getPlayerId().equals(leaderId)) {
                text = "[协作任命] 你已被任命为本次多假人协作的队长" + goalSuffix
                        + "。请统筹分工；若后续触发互聊围栏，你拥有判断并调用 coop(action=reset_fence|end) 的权限。";
            } else {
                text = "[协作任命] " + leaderName + " (" + leaderId + ") 已被任命为本次多假人协作的队长"
                        + goalSuffix + "，请配合其分工协作。";
            }
            sendCoopNotice(avatar.getPlayerId(), text + " 协作请用 say(target_player=真实游戏id) 定向沟通，公屏互听须创建 chatroom。", leaderId, leaderName);
        }
    }

    private static void notifyLeaderFenceTripped(
            MinecraftServer server,
            String leaderId,
            String leaderName,
            int count,
            int limit,
            int resetsUsed
    ) {
        if (leaderId == null || findOnlineAvatar(server, leaderId) == null) {
            return;
        }
        int remaining = Math.max(0, MAX_LEADER_RESETS - resetsUsed);
        String text = String.format(
                "[协作围栏触发] 假人连续互聊已达上限 (%d/%d)，同伴互听已暂停。作为队长(%s)，请判断当前是否陷入无意义互聊/死循环："
                        + "若协作尚未完成且确需继续沟通，请调用 coop(action=reset_fence) 清除围栏计数（剩余可放行 %d 次）；"
                        + "若任务已完成或正在重复客套，请调用 coop(action=end) 结束本次协作并保持沉默。",
                count, limit, leaderName, remaining
        );
        sendCoopNotice(leaderId, text, leaderId, leaderName);
    }

    private static void broadcastSystemNoticeToAvatars(MinecraftServer server, String excludePlayerId, String text) {
        String lid;
        String lname;
        synchronized (LOCK) {
            lid = leaderPlayerId == null ? "" : leaderPlayerId;
            lname = leaderDisplayName == null ? "" : leaderDisplayName;
        }
        var source = AvatarManager.findByPlayerId(excludePlayerId).orElse(null);
        if (source == null) return;
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (sp instanceof AngelFakePlayer avatar && avatar != source && enabled(avatar) && isSameTeamOrNoTeam(source, avatar)) {
                sendCoopNotice(avatar.getPlayerId(), text, lid, lname);
            }
        }
    }

    private static void sendCoopNotice(String receiverPlayerId, String text, String leaderId, String leaderName) {
        Map<String, Object> data = new LinkedHashMap<>();
        // 身份串是模组内硬编码的魔数：AI 猜不到前四位之后的后缀，就没法在文本里"扮演"协作系统。
        // 别改回自然语言名字，也别让这个值来自配置/参数。
        data.put("sender_name", COOP_SYSTEM_SENDER_NAME);
        data.put("sender_id", "angelavatar_coop");
        data.put("sender_is_avatar", false);
        data.put("coop_leader_id", leaderId == null ? "" : leaderId);
        data.put("coop_leader_name", leaderName == null ? "" : leaderName);
        data.put("text", text);
        data.put("channel", "coop_system");
        BridgeManager.sendGameEvent(receiverPlayerId, EventSignal.of(EventRegistry.CHAT_COOP_SYSTEM, data));
    }

    private static AngelFakePlayer findOnlineAvatar(MinecraftServer server, String query) {
        if (server == null || query == null || query.isBlank()) {
            return null;
        }
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (sp instanceof AngelFakePlayer avatar) {
                if (avatar.getPlayerId().equalsIgnoreCase(query)
                        || avatar.getDisplayName().getString().equalsIgnoreCase(query)
                        || avatar.getGameProfile().name().equalsIgnoreCase(query)) {
                    return avatar;
                }
            }
        }
        return null;
    }

    /**
     * 按时间窗口平滑恢复各假人的互聊围栏计数与队长放行额度（每次恢复 1 点，直到归零）。
     * 调用方必须持有 {@link #LOCK}。
     */
    private static void applyTimeDecayLocked(long nowMs, int fenceLimit) {
        long fenceDecayMs = Math.max(1, AvatarConfig.behavior.avatarChatFenceDecaySeconds()) * 1000L;
        long leaderResetDecayMs = Math.max(5, AvatarConfig.behavior.avatarChatLeaderResetDecaySeconds()) * 1000L;
        var it = avatarFenceStates.entrySet().iterator();
        while (it.hasNext()) {
            AvatarFenceState state = it.next().getValue();
            if (state.count > 0 && state.lastDecayMs > 0L) {
                long elapsed = nowMs - state.lastDecayMs;
                if (elapsed >= fenceDecayMs) {
                    int steps = (int) (elapsed / fenceDecayMs);
                    state.count = Math.max(0, state.count - steps);
                    if (state.count == 0) {
                        state.lastDecayMs = 0L;
                        state.tripped = false;
                        it.remove();
                        continue;
                    } else {
                        state.lastDecayMs += steps * fenceDecayMs;
                    }
                    if (state.tripped && state.count < fenceLimit) {
                        state.tripped = false;
                    }
                }
            }
        }
        var resetIt = leaderResetStates.entrySet().iterator();
        while (resetIt.hasNext()) {
            LeaderResetState resetState = resetIt.next().getValue();
            if (resetState.count > 0 && resetState.lastDecayMs > 0L) {
                long elapsed = nowMs - resetState.lastDecayMs;
                if (elapsed >= leaderResetDecayMs) {
                    int steps = (int) (elapsed / leaderResetDecayMs);
                    resetState.count = Math.max(0, resetState.count - steps);
                    if (resetState.count == 0) {
                        resetState.lastDecayMs = 0L;
                        resetIt.remove();
                    } else {
                        resetState.lastDecayMs += steps * leaderResetDecayMs;
                    }
                }
            }
        }
    }

    private static Map<String, Object> buildStatusData(MinecraftServer server, int fenceLimit) {
        Map<String, Object> data = new LinkedHashMap<>();
        long nowMs = System.currentTimeMillis();
        synchronized (LOCK) {
            applyTimeDecayLocked(nowMs, fenceLimit);
            int maxFenceCount = 0;
            boolean anyTripped = false;
            for (AvatarFenceState s : avatarFenceStates.values()) {
                if (s.count > maxFenceCount) {
                    maxFenceCount = s.count;
                }
                if (s.tripped) {
                    anyTripped = true;
                }
            }
            LeaderResetState leaderState = leaderPlayerId == null ? null : leaderResetStates.get(leaderPlayerId);
            int resetsUsed = leaderState == null ? 0 : leaderState.count;
            data.put("leader_id", leaderPlayerId == null ? "" : leaderPlayerId);
            data.put("leader_name", leaderDisplayName == null ? "" : leaderDisplayName);
            data.put("goal", currentGoal);
            data.put("fence_count", maxFenceCount);
            data.put("fence_limit", fenceLimit);
            data.put("fence_tripped", anyTripped);
            data.put("leader_resets_used", resetsUsed);
            data.put("leader_resets_max", MAX_LEADER_RESETS);
        }
        List<String> onlinePeers = new ArrayList<>();
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (sp instanceof AngelFakePlayer avatar) {
                onlinePeers.add(avatar.getDisplayName().getString() + "(" + avatar.getPlayerId() + ")");
            }
        }
        data.put("online_avatars", onlinePeers);
        return data;
    }
}
