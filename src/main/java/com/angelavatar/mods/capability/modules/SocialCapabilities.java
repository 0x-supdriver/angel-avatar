package com.angelavatar.mods.capability.modules;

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

    private SocialCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                SAY,
                "say",
                "在游戏内公屏发言或私聊指定玩家",
                CapabilityChannel.SPEECH,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("text", ParamSchema.ParamType.STRING),
                        ParamSchema.optional("target_player", ParamSchema.ParamType.STRING, "")
                ),
                SocialCapabilities::handleSay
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
    }

    private static CapabilityResult handleSay(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        String text = args.get("text").toString();
        String targetPlayer = args.getOrDefault("target_player", "").toString().trim();

        AngelFakePlayer player = ctx.fakePlayer();
        if (player != null) {
            MinecraftServer server = player.level().getServer();
            String speaker = player.getGameProfile().name();
            Component msg = Component.literal("<" + speaker + "> " + text);
            if (!targetPlayer.isEmpty()) {
                ServerPlayer target = server.getPlayerList().getPlayerByName(targetPlayer);
                if (target == null) {
                    return CapabilityResult.rejected("未找到在线私聊目标玩家: " + targetPlayer);
                }
                target.sendSystemMessage(Component.literal("[" + speaker + " -> 你] " + text));
            } else {
                server.getPlayerList().broadcastSystemMessage(msg, false);
            }
        }
        return CapabilityResult.success("已发送消息: " + text);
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
}
