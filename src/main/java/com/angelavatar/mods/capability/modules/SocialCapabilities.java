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

    /** 单条聊天消息推荐最大字符数（超出后自动按段落/句末标点切块分条发送，避免刷屏）。 */
    public static final int DEFAULT_MAX_CHUNK_CHARS = 60;

    private SocialCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                SAY,
                "say",
                "在游戏内公屏发言或私聊指定玩家（长文本或多段空行自动切块并按模拟打字节奏分条发送）",
                CapabilityChannel.SPEECH,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("text", ParamSchema.ParamType.STRING),
                        ParamSchema.optional("target_player", ParamSchema.ParamType.STRING, "")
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
                        ParamSchema.required("anim", ParamSchema.ParamType.STRING),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..72000")
                ),
                new EmoteHandler()
        ));

        registry.register(new Capability(
                IDLE_FIDGET,
                "idle_fidget",
                "待机小动作（IDLE 最低优先级通道）：0.5~2秒随机翻找预览背包物品，结束后还原且可被任意任务瞬间打断",
                CapabilityChannel.IDLE,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..40")
                ),
                new IdleFidgetHandler()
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

    private static final class SayHandler implements CapabilityHandler {
        private static final String KEY_CHUNKS = "say_chunks";
        private static final String KEY_INDEX = "say_index";
        private static final String KEY_TARGET = "say_target";
        private static final String KEY_NEXT_TICK = "say_next_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String rawText = args.get("text").toString();
            String targetPlayer = args.getOrDefault("target_player", "").toString().trim();
            List<String> chunks = splitChatChunks(rawText, DEFAULT_MAX_CHUNK_CHARS);
            if (chunks.isEmpty()) {
                return CapabilityResult.rejected("发言内容为空。");
            }

            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null && !targetPlayer.isEmpty()) {
                MinecraftServer server = player.level().getServer();
                if (server.getPlayerList().getPlayerByName(targetPlayer) == null) {
                    return CapabilityResult.rejected("未找到在线私聊目标玩家: " + targetPlayer);
                }
            }

            // 立即发出第 1 条
            sendSingleChunk(player, targetPlayer, chunks.get(0));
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
            MinecraftServer server = player.level().getServer();
            String speaker = player.getDisplayName().getString();
            if (!targetPlayer.isEmpty()) {
                ServerPlayer target = server.getPlayerList().getPlayerByName(targetPlayer);
                if (target != null) {
                    target.sendSystemMessage(Component.literal("[" + speaker + " -> 你] " + text));
                }
            } else {
                server.getPlayerList().broadcastSystemMessage(Component.literal("<" + speaker + "> " + text), false);
            }
        }
    }

    private static final class EmoteHandler implements CapabilityHandler {

        private static final String KEY_END_TICK = "emote_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String anim = args.get("anim").toString().trim();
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
     * 待机随机翻找物品小动作（IDLE 通道，最低优先级、随时可打断、结束后无损还原主手 0 号格）。
     *
     * <p>保持 2 tick 切换一格的固定火柴人速率，从随机起点按槽位顺序往后翻找，时长越长翻过格子越多；
     * 翻找期间平滑低头看手，结束后平滑抬回原来的视角方向。
     */
    private static final class IdleFidgetHandler implements CapabilityHandler {
        private static final String KEY_END_TICK = "idle_fidget_end";
        private static final String KEY_NEXT_STEP = "idle_fidget_next";
        private static final String KEY_SWAPPED_SLOT = "idle_fidget_swapped";
        private static final String KEY_CURSOR_IDX = "idle_fidget_cursor";
        private static final String KEY_ORIG_YAW = "idle_fidget_orig_yaw";
        private static final String KEY_ORIG_PITCH = "idle_fidget_orig_pitch";
        private static final String KEY_LOOK_YAW = "idle_fidget_look_yaw";
        private static final String KEY_LOOK_PITCH = "idle_fidget_look_pitch";
        private static final String KEY_RESTORE_LOOK_END = "idle_fidget_restore_look_end";
        private static final long STEP_INTERVAL_TICKS = 2L;
        private static final long RESTORE_LOOK_MAX_TICKS = 10L;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive() || player.isUsingItem() || player.isPassenger()) {
                return CapabilityResult.failed("当前不适合执行待机翻找动作。");
            }
            var inv = player.getInventory();
            List<Integer> candidates = collectNonEmptyOtherSlots(inv);
            if (candidates.isEmpty()) {
                return CapabilityResult.failed("背包无其他可预览物品。");
            }
            var beh = com.angelavatar.mods.config.AvatarConfig.behavior;
            int minDur = beh.idleFidgetDurationMinTicks();
            int maxDur = beh.idleFidgetDurationMaxTicks();
            int reqDur = args.get("duration_ticks") instanceof Number n ? n.intValue() : 0;
            int duration = reqDur > 0
                    ? Math.max(4, Math.min(200, reqDur))
                    : (minDur + player.getRandom().nextInt(Math.max(1, maxDur - minDur + 1)));
            int startCursor = player.getRandom().nextInt(candidates.size());

            float origYaw = player.getYRot();
            float origPitch = player.getXRot();
            float lookYaw = origYaw + 10.0F;
            float lookPitch = Math.max(origPitch, 42.0F);

            inv.setSelectedSlot(0);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            task.putState(KEY_NEXT_STEP, ctx.gameTime());
            task.putState(KEY_SWAPPED_SLOT, -1);
            task.putState(KEY_CURSOR_IDX, startCursor);
            task.putState(KEY_ORIG_YAW, origYaw);
            task.putState(KEY_ORIG_PITCH, origPitch);
            task.putState(KEY_LOOK_YAW, lookYaw);
            task.putState(KEY_LOOK_PITCH, lookPitch);
            task.putState(KEY_RESTORE_LOOK_END, 0L);
            return CapabilityResult.accepted(task.uuid(), "开始待机低头翻找物品（" + duration + " tick，2t/格）");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive() || player.isUsingItem() || player.isPassenger()) {
                restore(player, task);
                return true;
            }
            // 收尾阶段：翻完后平滑抬回原本的视角方向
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

            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                restore(player, task);
                task.putState(KEY_RESTORE_LOOK_END, ctx.gameTime() + RESTORE_LOOK_MAX_TICKS);
                return false;
            }

            // 翻找期间平滑低头看手
            Float lookYaw = task.getState(KEY_LOOK_YAW, Float.class);
            Float lookPitch = task.getState(KEY_LOOK_PITCH, Float.class);
            if (lookYaw != null && lookPitch != null) {
                GameInteractionHelper.smoothLookTowards(player, lookYaw, lookPitch, 18.0F, 16.0F);
            }

            Long nextStep = task.getState(KEY_NEXT_STEP, Long.class);
            if (nextStep != null && ctx.gameTime() < nextStep) {
                return false;
            }
            // 先还原上一次临时换入 0 号格的物品，再从当前游标按序号顺着翻下一格（固定 2 tick/格）
            restore(player, task);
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

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            restore(ctx.fakePlayer(), task);
        }

        private static void restore(AngelFakePlayer player, Task task) {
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
