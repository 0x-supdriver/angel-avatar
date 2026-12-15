package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x5 交流与演出子模块（Social）。
 */
public final class SocialCapabilities {

    public static final int SAY = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x00);
    public static final int EMOTE = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x01);
    public static final int IDLE_FIDGET = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x02);
    public static final int CHATROOM = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x04);
    public static final int COOP = CapabilityId.encode(CapabilityId.MODULE_SOCIAL, 0x03);

    /** 单条聊天消息推荐最大字符数（超出后自动按段落/句末标点切块分条发送，避免刷屏）。 */
    public static final int DEFAULT_MAX_CHUNK_CHARS = 60;

    private SocialCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                SAY,
                "say",
                "无 target_player 时发游戏公屏，真人可见，仅同一 chatroom 内同维度 32 格内的同队假人互听。长文分段展示，整条只计一次。target_player 填真实游戏id私聊真人或活跃 coop 同队假人，不自动建队。",
                CapabilityChannel.SPEECH,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("text", ParamSchema.ParamType.STRING, "len:1..500"),
                        ParamSchema.optional("target_player", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                new SayHandler()
        ));

        registry.register(new Capability(
                EMOTE,
                "emote",
                "触发 Fox / YSM 表情与动画演出（仅调用 Fox 接口）",
                CapabilityChannel.ANIMATION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("anim", ParamSchema.ParamType.STRING, "len:1..256"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..72000")
                ),
                new EmoteHandler()
        ));

        registry.register(new Capability(
                IDLE_FIDGET,
                "idle_fidget",
                "待机小动作（IDLE 最低优先级通道）：随机执行低头翻背包、四处张望或翻箱倒柜，随时可打断",
                CapabilityChannel.IDLE,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..200"),
                        ParamSchema.optional("style", ParamSchema.ParamType.ENUM, "auto",
                                "auto|fidget_bag|look_around|peek_container")
                ),
                new IdleFidgetHandler()
        ));

        registry.register(new Capability(
                COOP,
                "coop",
                "任务协作。start 显式建队，队长可更新 goal。status 查状态，队长可 transfer_leader 移交、reset_fence 放行或 end 结束。"
                        + "仅 say(target_player=真实游戏id) 定向互听，不开放公屏。成员与队长同属原版队伍或均无队伍。"
                        + "每人独立围栏，放行额度随时间恢复，真人发言重置围栏。每 30 秒提醒队长，不影响 chatroom 的时限和条数。",
                CapabilityChannel.SPEECH,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("action", ParamSchema.ParamType.ENUM,
                                "start|status|reset_fence|end|transfer_leader"),
                        ParamSchema.optional("goal", ParamSchema.ParamType.STRING, "", "len:0..200"),
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("reason", ParamSchema.ParamType.STRING, "", "len:0..200")
                ),
                (ctx, task, args) -> AvatarCoopCoordinator.executeCoop(ctx, args)
        ));

        registry.register(new Capability(
                CHATROOM, "chatroom",
                "临时公屏互听。create 必填 members（其他在线假人 player_id 数组，自己自动加入）和 duration_seconds，topic 可选。"
                        + "成员须同队或均无队伍、同维度且距创建者 32 格内。用无目标 say 公屏交谈，真人可见。"
                        + "每人限一房，不可续期或增员，真人插话及 coop 放行均不重置。status 查成员和余额，leave 退出，创建者可 end。"
                        + "创建者退出、不足两人、超时或条数耗尽即静默解散。退出或解散后个人冷却，不能建房或被邀请。",
                CapabilityChannel.NONE, true, true, 0,
                List.of(
                        ParamSchema.required("action", ParamSchema.ParamType.ENUM, "create|status|leave|end"),
                        ParamSchema.optional("members", ParamSchema.ParamType.STRING_LIST, null),
                        ParamSchema.optional("duration_seconds", ParamSchema.ParamType.INT, null, "1.."),
                        ParamSchema.optional("topic", ParamSchema.ParamType.STRING, null, "len:0..200")
                ),
                new ChatroomHandler()
        ));
    }

    /**
     * 将 LLM 返回的多段空行/长文本自动切分为适合 MC 聊天栏阅读的短句列表。
     */
    public static List<String> splitChatChunks(String raw, int maxChars) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        int limit = Math.max(12, maxChars);
        List<String> chunks = new ArrayList<>();
        String[] paragraphs = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n+");
        for (String para : paragraphs) {
            String trimmed = para.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() <= limit) {
                chunks.add(trimmed);
                continue;
            }
            // 超长段落：优先按句末标点（。！？!?；;）切分，其次逗号/空格，最后硬切
            int start = 0;
            while (start < trimmed.length()) {
                int remain = trimmed.length() - start;
                if (remain <= limit) {
                    String tail = trimmed.substring(start).trim();
                    if (!tail.isEmpty()) {
                        chunks.add(tail);
                    }
                    break;
                }
                int cut = findBestSplitPoint(trimmed, start, start + limit);
                String part = trimmed.substring(start, cut).trim();
                if (!part.isEmpty()) {
                    chunks.add(part);
                }
                start = cut;
                while (start < trimmed.length() && Character.isWhitespace(trimmed.charAt(start))) {
                    start++;
                }
            }
        }
        return chunks;
    }

    private static int findBestSplitPoint(String text, int start, int maxEnd) {
        int minSearch = start + Math.max(8, (maxEnd - start) / 3);
        for (int i = maxEnd; i > minSearch; i--) {
            char c = text.charAt(i - 1);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '；' || c == ';') {
                return i;
            }
        }
        for (int i = maxEnd; i > minSearch; i--) {
            char c = text.charAt(i - 1);
            if (c == '，' || c == ',' || c == '、' || Character.isWhitespace(c)) {
                return i;
            }
        }
        // 避免把数字/小数或英文单词从中间劈开（例如 "7.8格" 不要在 7.8 后断开）
        for (int i = maxEnd; i > minSearch; i--) {
            char prev = text.charAt(i - 1);
            char next = text.charAt(i);
            boolean insideNumberOrWord = (Character.isDigit(prev) || prev == '.') && (Character.isDigit(next) || next == '.' || next == '格');
            boolean insideAsciiWord = prev < 128 && Character.isLetterOrDigit(prev) && next < 128 && Character.isLetterOrDigit(next);
            if (!insideNumberOrWord && !insideAsciiWord) {
                return i;
            }
        }
        return maxEnd;
    }

    /** say 限速状态；限速本身由 limits.yml 的 say_rate_limit_* 控制，默认 0 = 关闭。 */
    private static final java.util.Map<String, long[]> SAY_RATE = new java.util.concurrent.ConcurrentHashMap<>();

    /** P19：剥掉 § 格式码与不可见控制字符，避免伪造系统口吻或污染聊天栏。 */
    public static String sanitizeChatText(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("§", "").replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]", "");
    }

    private static boolean allowSayRate(AngelFakePlayer player, long now) {
        var limits = com.angelavatar.mods.config.AvatarConfig.limits;
        int maxMessages = limits.sayRateLimitMaxMessages();
        if (maxMessages <= 0) {
            // 0 = 关闭限速（默认）
            return true;
        }
        int windowTicks = Math.max(1, limits.sayRateLimitWindowTicks());
        long[] state = SAY_RATE.computeIfAbsent(player.getPlayerId(), k -> new long[]{now, 0L});
        synchronized (state) {
            if (now - state[0] >= windowTicks) {
                state[0] = now;
                state[1] = 0L;
            }
            if (state[1] >= maxMessages) {
                return false;
            }
            state[1]++;
            return true;
        }
    }

    private static final class ChatroomHandler implements CapabilityHandler {
        @Override
        public String describe(String description) {
            var limits = com.angelavatar.mods.config.AvatarConfig.limits;
            return description + "建房时长 " + limits.chatroomMinSeconds() + ".." + limits.chatroomMaxSeconds()
                    + " 秒，全房 " + limits.chatroomMaxMessages() + " 条，个人冷却 " + limits.chatroomCooldownSeconds() + " 秒。";
        }

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            return AvatarCoopCoordinator.executeRoom(ctx, args);
        }
    }

    private static final class SayHandler implements CapabilityHandler {
        private static final String KEY_CHUNKS = "say_chunks";
        private static final String KEY_INDEX = "say_index";
        private static final String KEY_TARGET = "say_target";
        private static final String KEY_NEXT_TICK = "say_next_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String rawText = sanitizeChatText(args.get("text").toString());
            String targetPlayer = args.getOrDefault("target_player", "").toString().trim();
            List<String> chunks = splitChatChunks(rawText, DEFAULT_MAX_CHUNK_CHARS);
            if (chunks.isEmpty()) {
                return CapabilityResult.rejected("发言内容为空。");
            }

            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null && !allowSayRate(player, ctx.gameTime())) {
                var limits = com.angelavatar.mods.config.AvatarConfig.limits;
                return CapabilityResult.rejected("发言过于频繁（每 " + limits.sayRateLimitWindowTicks()
                        + " tick 最多 " + limits.sayRateLimitMaxMessages() + " 条），请稍后再试。");
            }
            if (player != null && !targetPlayer.isEmpty()) {
                MinecraftServer server = player.level().getServer();
                var recipient = server.getPlayerList().getPlayerByName(targetPlayer);
                if (recipient == null) {
                    return CapabilityResult.rejected("未找到在线私聊目标玩家: " + targetPlayer);
                }
                if (recipient instanceof AngelFakePlayer avatar
                        && !AvatarCoopCoordinator.forwardWhisper(player, avatar, rawText.trim())) {
                    return CapabilityResult.rejected("假人私聊需处于同队 coop 协作，且互听开启、围栏未触发");
                }
            }

            // 立即发出第 1 条
            sendSingleChunk(player, targetPlayer, chunks.get(0));
            // 聊天室按完整原文转发一次，游戏内分段不再触发互听。
            if (targetPlayer.isEmpty()) AvatarCoopCoordinator.broadcastToRoom(player, rawText.trim());
            if (chunks.size() == 1) {
                return CapabilityResult.success("已发送消息: " + chunks.get(0));
            }

            // 多段/长文本：后续条按模拟打字节奏逐条发出
            task.putState(KEY_CHUNKS, chunks);
            task.putState(KEY_INDEX, 1);
            task.putState(KEY_TARGET, targetPlayer);
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + computeTypingDelayTicks(chunks.get(1)));
            return CapabilityResult.accepted(task.uuid(),
                    "已切分为 " + chunks.size() + " 条消息并按打字节奏分条发送。");
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            List<String> chunks = task.getState(KEY_CHUNKS, List.class);
            Integer idx = task.getState(KEY_INDEX, Integer.class);
            Long nextTick = task.getState(KEY_NEXT_TICK, Long.class);
            if (chunks == null || idx == null || idx >= chunks.size()) {
                return true;
            }
            if (nextTick != null && ctx.gameTime() < nextTick) {
                return false;
            }
            String targetPlayer = task.getState(KEY_TARGET, String.class);
            sendSingleChunk(ctx.fakePlayer(), targetPlayer == null ? "" : targetPlayer, chunks.get(idx));
            int nextIdx = idx + 1;
            if (nextIdx >= chunks.size()) {
                return true;
            }
            task.putState(KEY_INDEX, nextIdx);
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + computeTypingDelayTicks(chunks.get(nextIdx)));
            return false;
        }

        private static long computeTypingDelayTicks(String chunk) {
            int len = chunk == null ? 0 : chunk.length();
            return Math.max(16L, Math.min(45L, 12L + len / 2L));
        }

        private static void sendSingleChunk(AngelFakePlayer player, String targetPlayer, String text) {
            if (player == null) {
                return;
            }
            // P19：出口再净化一次，防止分块/转发路径绕过入口过滤
            text = sanitizeChatText(text);
            MinecraftServer server = player.level().getServer();
            String speaker = player.getDisplayName().getString();
            if (!targetPlayer.isEmpty()) {
                ServerPlayer target = server.getPlayerList().getPlayerByName(targetPlayer);
                if (target != null) {
                    target.sendSystemMessage(Component.literal("[" + speaker + " -> 你] " + text));
                    com.angelavatar.mods.network.AngelNetwork.broadcastChatBubble(player, target, text);
                }
            } else {
                server.getPlayerList().broadcastSystemMessage(Component.literal("<" + speaker + "> " + text), false);
                com.angelavatar.mods.network.AngelNetwork.broadcastChatBubble(player, null, text);
            }
        }
    }

    private static final class EmoteHandler implements CapabilityHandler {

        private static final String KEY_END_TICK = "emote_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String anim = args.get("anim").toString().trim();
            // 拍板口径：不做白名单，只限制长度——UTF-8 超过 256 字节直接拒绝
            int animBytes = anim.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (animBytes > 256) {
                return CapabilityResult.failed("动画名过长（" + animBytes + " 字节 > 256 字节上限），已拒绝。");
            }
            int duration = ((Number) args.get("duration_ticks")).intValue();

            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                boolean ok = GameInteractionHelper.playFoxEmote(player, anim);
                if (!ok) {
                    return CapabilityResult.failed("调用 Fox 播放表情失败: " + anim);
                }
            }
            if (duration <= 0) {
                return CapabilityResult.success("已触发 Fox 表情动画: " + anim);
            }
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            return CapabilityResult.accepted(task.uuid(),
                    "已触发 Fox 表情动画 " + anim + "，持续 " + duration + " tick。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            GameInteractionHelper.stopFoxEmote(ctx.fakePlayer());
        }
    }

    /**
     * 活人感待机小动作池（IDLE 通道，最低优先级、随时可打断、零伤害/零破坏/不上报数据）：
     * <ul>
     *   <li>{@code fidget_bag}：低头看手 2t/格顺序翻找背包并还原；</li>
     *   <li>{@code look_around}：四处张望或瞟向附近玩家/小动物后转回；</li>
     *   <li>{@code crouch_jump}：经典 MC 快速蹲起 2~3 下或原地小跳；</li>
     *   <li>{@code air_swing}：纯动画无害空挥 1~2 下（不造成伤害、不破坏方块）；</li>
     *   <li>{@code peek_container}：随机翻箱倒柜（箱子/木桶/熔炉等，挥手+开盖动画+关盖换下一个，不拿不放不上报）。</li>
     * </ul>
     */
    private static final class IdleFidgetHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_STYLE = "idle_style";
        private static final String KEY_END_TICK = "idle_fidget_end";
        private static final String KEY_NEXT_STEP = "idle_fidget_next";
        private static final String KEY_SWAPPED_SLOT = "idle_fidget_swapped";
        private static final String KEY_CURSOR_IDX = "idle_fidget_cursor";
        private static final String KEY_ORIG_YAW = "idle_fidget_orig_yaw";
        private static final String KEY_ORIG_PITCH = "idle_fidget_orig_pitch";
        private static final String KEY_LOOK_YAW = "idle_fidget_look_yaw";
        private static final String KEY_LOOK_PITCH = "idle_fidget_look_pitch";
        private static final String KEY_RESTORE_LOOK_END = "idle_fidget_restore_look_end";
        private static final String KEY_COUNTER = "idle_fidget_counter";
        private static final String KEY_SUB_MODE = "idle_fidget_sub_mode";
        private static final String KEY_CONTAINERS = "idle_fidget_containers";
        private static final String KEY_OPEN_POS = "idle_fidget_open_pos";
        private static final String KEY_PHASE = "idle_fidget_phase";
        private static final long STEP_INTERVAL_TICKS = 2L;
        private static final long RESTORE_LOOK_MAX_TICKS = 10L;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive() || player.isUsingItem() || player.isPassenger()) {
                return CapabilityResult.failed("当前不适合执行待机动作。");
            }
            var inv = player.getInventory();
            List<Integer> bagSlots = collectNonEmptyOtherSlots(inv);
            List<net.minecraft.core.BlockPos> nearbyContainers = findNearbyContainers(player, 4);

            var beh = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(player.getPlayerId());
            String reqStyle = args.get("style") != null ? String.valueOf(args.get("style")).trim().toLowerCase() : "auto";
            String style = chooseStyle(player, beh, reqStyle, !bagSlots.isEmpty(), !nearbyContainers.isEmpty());
            if (style == null) {
                return CapabilityResult.failed("当前无可执行的待机动作。");
            }
            int minDur = beh.idleFidgetDurationMinTicks();
            int maxDur = beh.idleFidgetDurationMaxTicks();
            int reqDur = args.get("duration_ticks") instanceof Number n ? n.intValue() : 0;
            int duration = reqDur > 0
                    ? Math.max(4, Math.min(200, reqDur))
                    : (minDur + player.getRandom().nextInt(Math.max(1, maxDur - minDur + 1)));

            float origYaw = player.getYRot();
            float origPitch = player.getXRot();
            task.putState(KEY_STYLE, style);
            task.putState(KEY_ORIG_YAW, origYaw);
            task.putState(KEY_ORIG_PITCH, origPitch);
            task.putState(KEY_SWAPPED_SLOT, -1);
            task.putState(KEY_RESTORE_LOOK_END, 0L);

            switch (style) {
                case "fidget_bag" -> {
                    if (bagSlots.isEmpty()) {
                        return CapabilityResult.failed("背包无其他可预览物品。");
                    }
                    inv.setSelectedSlot(0);
                    task.putState(KEY_END_TICK, ctx.gameTime() + duration);
                    task.putState(KEY_NEXT_STEP, ctx.gameTime());
                    task.putState(KEY_CURSOR_IDX, player.getRandom().nextInt(bagSlots.size()));
                    task.putState(KEY_LOOK_YAW, origYaw + 10.0F);
                    task.putState(KEY_LOOK_PITCH, Math.max(origPitch, 42.0F));
                }
                case "look_around" -> {
                    float[] targetLook = pickLookAroundTarget(player, origYaw, origPitch);
                    int lookDur = Math.max(20, Math.min(45, duration + 12));
                    task.putState(KEY_END_TICK, ctx.gameTime() + lookDur);
                    task.putState(KEY_LOOK_YAW, targetLook[0]);
                    task.putState(KEY_LOOK_PITCH, targetLook[1]);
                }
                case "peek_container" -> {
                    if (nearbyContainers.isEmpty()) {
                        return CapabilityResult.failed("附近 4 格内无可用容器。");
                    }
                    java.util.Collections.shuffle(nearbyContainers, new java.util.Random(player.getRandom().nextLong()));
                    int count = Math.min(nearbyContainers.size(), 1 + player.getRandom().nextInt(2));
                    task.putState(KEY_CONTAINERS, new ArrayList<>(nearbyContainers.subList(0, count)));
                    task.putState(KEY_CURSOR_IDX, 0);
                    task.putState(KEY_PHASE, "aim");
                    task.putState(KEY_NEXT_STEP, ctx.gameTime());
                    task.putState(KEY_END_TICK, ctx.gameTime() + 120L);
                }
                default -> {
                    return CapabilityResult.failed("未知待机风格: " + style);
                }
            }
            return CapabilityResult.accepted(task.uuid(), "开始待机小动作 [" + style + "]");
        }

        private static String chooseStyle(AngelFakePlayer player,
                                          com.angelavatar.mods.config.BehaviorConfig beh,
                                          String reqStyle, boolean hasBag, boolean hasContainers) {
            if (!"auto".equals(reqStyle)) {
                return reqStyle;
            }
            List<String> pool = new ArrayList<>();
            if (hasBag && beh.idleFidgetBag()) {
                pool.add("fidget_bag");
                pool.add("fidget_bag");
            }
            if (beh.idleLookAround()) {
                pool.add("look_around");
            }
            if (hasContainers && beh.idlePeekContainer()) {
                pool.add("peek_container");
                pool.add("peek_container");
            }
            if (pool.isEmpty()) {
                return null;
            }
            return pool.get(player.getRandom().nextInt(pool.size()));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive() || player.isUsingItem() || player.isPassenger()) {
                cleanup(player, task);
                return true;
            }
            // 收尾阶段：平滑抬回原本的视角方向
            Long restoreLookEnd = task.getState(KEY_RESTORE_LOOK_END, Long.class);
            if (restoreLookEnd != null && restoreLookEnd > 0L) {
                Float origYaw = task.getState(KEY_ORIG_YAW, Float.class);
                Float origPitch = task.getState(KEY_ORIG_PITCH, Float.class);
                if (origYaw == null || origPitch == null) {
                    return true;
                }
                boolean restored = GameInteractionHelper.smoothLookTowards(player, origYaw, origPitch, 22.0F, 18.0F);
                return restored || ctx.gameTime() >= restoreLookEnd;
            }

            String style = task.getState(KEY_STYLE, String.class);
            if (style == null) {
                return true;
            }
            return switch (style) {
                case "fidget_bag" -> tickFidgetBag(ctx, task, player);
                case "look_around" -> tickLookAround(ctx, task, player);
                case "peek_container" -> tickPeekContainer(ctx, task, player);
                default -> true;
            };
        }

        private boolean tickFidgetBag(AvatarRuntimeContext ctx, Task task, AngelFakePlayer player) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                restoreBagSlot(player, task);
                task.putState(KEY_RESTORE_LOOK_END, ctx.gameTime() + RESTORE_LOOK_MAX_TICKS);
                return false;
            }
            Float lookYaw = task.getState(KEY_LOOK_YAW, Float.class);
            Float lookPitch = task.getState(KEY_LOOK_PITCH, Float.class);
            if (lookYaw != null && lookPitch != null) {
                GameInteractionHelper.smoothLookTowards(player, lookYaw, lookPitch, 18.0F, 16.0F);
            }
            Long nextStep = task.getState(KEY_NEXT_STEP, Long.class);
            if (nextStep != null && ctx.gameTime() < nextStep) {
                return false;
            }
            restoreBagSlot(player, task);
            var inv = player.getInventory();
            List<Integer> candidates = collectNonEmptyOtherSlots(inv);
            if (candidates.isEmpty()) {
                task.putState(KEY_RESTORE_LOOK_END, ctx.gameTime() + RESTORE_LOOK_MAX_TICKS);
                return false;
            }
            Integer cursor = task.getState(KEY_CURSOR_IDX, Integer.class);
            int idx = (cursor == null ? 0 : cursor) % candidates.size();
            int picked = candidates.get(idx);
            swapSlots(inv, 0, picked);
            inv.setSelectedSlot(0);
            inv.setChanged();
            task.putState(KEY_SWAPPED_SLOT, picked);
            task.putState(KEY_CURSOR_IDX, (idx + 1) % candidates.size());
            task.putState(KEY_NEXT_STEP, ctx.gameTime() + STEP_INTERVAL_TICKS);
            return false;
        }

        private boolean tickLookAround(AvatarRuntimeContext ctx, Task task, AngelFakePlayer player) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                task.putState(KEY_RESTORE_LOOK_END, ctx.gameTime() + RESTORE_LOOK_MAX_TICKS);
                return false;
            }
            Float lookYaw = task.getState(KEY_LOOK_YAW, Float.class);
            Float lookPitch = task.getState(KEY_LOOK_PITCH, Float.class);
            if (lookYaw != null && lookPitch != null) {
                GameInteractionHelper.smoothLookTowards(player, lookYaw, lookPitch, 14.0F, 12.0F);
            }
            return false;
        }

        @SuppressWarnings("unchecked")
        private boolean tickPeekContainer(AvatarRuntimeContext ctx, Task task, AngelFakePlayer player) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            List<net.minecraft.core.BlockPos> list = task.getState(KEY_CONTAINERS, List.class);
            Integer idx = task.getState(KEY_CURSOR_IDX, Integer.class);
            if (endTick == null || ctx.gameTime() >= endTick || list == null || idx == null || idx >= list.size()) {
                closeOpenedContainer(player, task);
                task.putState(KEY_RESTORE_LOOK_END, ctx.gameTime() + RESTORE_LOOK_MAX_TICKS);
                return false;
            }
            net.minecraft.core.BlockPos pos = list.get(idx);
            // 每次推进前实时校验容器仍在原地，若已被破坏变为空气则直接跳过，绝不对空气挥手或播音效
            if (!isPeekableContainer(player.level(), pos)) {
                closeOpenedContainer(player, task);
                task.putState(KEY_CURSOR_IDX, idx + 1);
                task.putState(KEY_PHASE, "aim");
                task.putState(KEY_NEXT_STEP, ctx.gameTime() + 2L);
                return false;
            }
            float[] angles = GameInteractionHelper.computeLookAngles(
                    player.getEyePosition(), net.minecraft.world.phys.Vec3.atCenterOf(pos));
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 24.0F, 18.0F);
            String phase = task.getState(KEY_PHASE, String.class);
            Long nextStep = task.getState(KEY_NEXT_STEP, Long.class);

            if ("aim".equals(phase)) {
                if (!aimed && (nextStep == null || ctx.gameTime() < nextStep + 8L)) {
                    return false;
                }
                player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
                openContainerVisual(player, pos);
                task.putState(KEY_OPEN_POS, pos);
                task.putState(KEY_PHASE, "open");
                task.putState(KEY_NEXT_STEP, ctx.gameTime() + 18L + player.getRandom().nextInt(14));
                return false;
            }
            if ("open".equals(phase)) {
                if (nextStep != null && ctx.gameTime() < nextStep) {
                    return false;
                }
                closeOpenedContainer(player, task);
                task.putState(KEY_CURSOR_IDX, idx + 1);
                task.putState(KEY_PHASE, "aim");
                task.putState(KEY_NEXT_STEP, ctx.gameTime() + 6L);
                return false;
            }
            return true;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            cleanup(ctx.fakePlayer(), task);
        }

        private static void cleanup(AngelFakePlayer player, Task task) {
            if (player == null) {
                return;
            }
            restoreBagSlot(player, task);
            closeOpenedContainer(player, task);
            if ("crouch_jump".equals(task.getState(KEY_STYLE, String.class))) {
                player.setShiftKeyDown(false);
            }
        }

        private static void restoreBagSlot(AngelFakePlayer player, Task task) {
            if (player == null) {
                return;
            }
            Integer swapped = task.getState(KEY_SWAPPED_SLOT, Integer.class);
            if (swapped != null && swapped >= 1 && swapped < 36) {
                var inv = player.getInventory();
                swapSlots(inv, 0, swapped);
                inv.setSelectedSlot(0);
                inv.setChanged();
                task.putState(KEY_SWAPPED_SLOT, -1);
            }
        }

        private static boolean isPeekableContainer(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
            var state = level.getBlockState(pos);
            if (state.isAir()) {
                return false;
            }
            var block = state.getBlock();
            return block instanceof net.minecraft.world.level.block.ChestBlock
                    || block instanceof net.minecraft.world.level.block.EnderChestBlock
                    || block instanceof net.minecraft.world.level.block.BarrelBlock
                    || block instanceof net.minecraft.world.level.block.ShulkerBoxBlock
                    || block instanceof net.minecraft.world.level.block.AbstractFurnaceBlock;
        }

        private static void openContainerVisual(AngelFakePlayer player, net.minecraft.core.BlockPos pos) {
            var level = player.level();
            if (!isPeekableContainer(level, pos)) {
                return;
            }
            var state = level.getBlockState(pos);
            var block = state.getBlock();
            if (block instanceof net.minecraft.world.level.block.BarrelBlock) {
                if (state.hasProperty(net.minecraft.world.level.block.BarrelBlock.OPEN)) {
                    level.setBlock(pos, state.setValue(net.minecraft.world.level.block.BarrelBlock.OPEN, true), 3);
                }
                level.playSound(null, pos, net.minecraft.sounds.SoundEvents.BARREL_OPEN,
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
            } else if (block instanceof net.minecraft.world.level.block.ChestBlock
                    || block instanceof net.minecraft.world.level.block.EnderChestBlock
                    || block instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
                level.blockEvent(pos, block, 1, 1);
                level.playSound(null, pos, net.minecraft.sounds.SoundEvents.CHEST_OPEN,
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
            }
            // 熔炉等无盖容器仅做转头+挥手查看，不播箱子开关音效
        }

        private static void closeOpenedContainer(AngelFakePlayer player, Task task) {
            if (player == null) {
                return;
            }
            var openPos = task.getState(KEY_OPEN_POS, net.minecraft.core.BlockPos.class);
            if (openPos != null) {
                var level = player.level();
                if (isPeekableContainer(level, openPos)) {
                    var state = level.getBlockState(openPos);
                    var block = state.getBlock();
                    if (block instanceof net.minecraft.world.level.block.BarrelBlock) {
                        if (state.hasProperty(net.minecraft.world.level.block.BarrelBlock.OPEN)) {
                            level.setBlock(openPos, state.setValue(net.minecraft.world.level.block.BarrelBlock.OPEN, false), 3);
                        }
                        level.playSound(null, openPos, net.minecraft.sounds.SoundEvents.BARREL_CLOSE,
                                net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
                    } else if (block instanceof net.minecraft.world.level.block.ChestBlock
                            || block instanceof net.minecraft.world.level.block.EnderChestBlock
                            || block instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
                        level.blockEvent(openPos, block, 1, 0);
                        level.playSound(null, openPos, net.minecraft.sounds.SoundEvents.CHEST_CLOSE,
                                net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
                    }
                }
                task.putState(KEY_OPEN_POS, null);
            }
        }

        private static List<net.minecraft.core.BlockPos> findNearbyContainers(AngelFakePlayer player, int radius) {
            List<net.minecraft.core.BlockPos> found = new ArrayList<>();
            var origin = player.blockPosition();
            var level = player.level();
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -1; dy <= 2; dy++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        var pos = origin.offset(dx, dy, dz);
                        if (isPeekableContainer(level, pos)) {
                            found.add(pos);
                        }
                    }
                }
            }
            return found;
        }

        private static float[] pickLookAroundTarget(AngelFakePlayer player, float origYaw, float origPitch) {
            var nearby = player.level().getEntitiesOfClass(
                    net.minecraft.world.entity.LivingEntity.class,
                    player.getBoundingBox().inflate(8.0D),
                    e -> e != player && e.isAlive()
            );
            if (!nearby.isEmpty() && player.getRandom().nextDouble() < 0.65D) {
                var chosen = nearby.get(player.getRandom().nextInt(nearby.size()));
                return GameInteractionHelper.computeLookAngles(player.getEyePosition(), chosen.getEyePosition());
            }
            float yawOffset = (player.getRandom().nextBoolean() ? 1.0F : -1.0F)
                    * (30.0F + player.getRandom().nextFloat() * 50.0F);
            float pitch = -25.0F + player.getRandom().nextFloat() * 45.0F;
            return new float[]{origYaw + yawOffset, pitch};
        }

        private static List<Integer> collectNonEmptyOtherSlots(net.minecraft.world.entity.player.Inventory inv) {
            List<Integer> slots = new ArrayList<>();
            for (int i = 1; i < 36; i++) {
                if (!inv.getItem(i).isEmpty()) {
                    slots.add(i);
                }
            }
            return slots;
        }

        private static void swapSlots(net.minecraft.world.entity.player.Inventory inv, int a, int b) {
            var tmp = inv.getItem(a);
            inv.setItem(a, inv.getItem(b));
            inv.setItem(b, tmp);
        }
    }
}
