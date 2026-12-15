package com.angelavatar.mods.entity;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;

import org.slf4j.Logger;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.capability.modules.GameInteractionHelper;
import com.angelavatar.mods.capability.modules.HeadCapabilities;
import com.angelavatar.mods.vision.VisionTurn;

/**
 * 天使化身假玩家。类名包含 {@code fakeplayer}，供 Fox Model Loader 自动识别渲染。
 */
public class AngelFakePlayer extends ServerPlayer {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String playerId;
    private final String displayName;
    private final CapabilitySet capabilitySet;
    private final VisionTurn visionTurn = new VisionTurn(yaw -> GameInteractionHelper.smoothLookTowards(
            this, yaw, getXRot(), HeadCapabilities.MAX_YAW_STEP, 0.0F));

    /** 仅登记本次观察的绝对方位。转向不会改变视锥的即时判定。 */
    public void requestVisionTurn(double bearing) {
        visionTurn.request(bearing, level().getGameTime());
    }

    // 预览时真实物品槽会反复交换，主动同步等到落位或取消后再检查。
    private long handPreviewUntil = Long.MIN_VALUE;

    public void setHandPreviewUntil(long tick) {
        handPreviewUntil = tick;
    }

    public boolean isPreviewingHand() {
        return level().getGameTime() < handPreviewUntil;
    }

    private Vec3 home = Vec3.ZERO;
    private Vec3 pendingExternalMotion;
    private long nextIdleFidgetTick = 0L;
    /** 假人背包防崩溃自动落盘：每 600 tick（30 秒）定时落盘，背包变更后 40 tick（2 秒）防抖落盘。 */
    private static final long AUTO_SAVE_INTERVAL_TICKS = 600L;
    private static final long INV_DIRTY_DEBOUNCE_TICKS = 40L;
    private int lastSavedInvChangeCount = -1;
    private long invDirtySinceTick = -1L;
    private long lastAutoSaveTick = 0L;

    public AngelFakePlayer(MinecraftServer server, ServerLevel level, GameProfile profile,
                           ClientInformation clientInformation, String playerId, String displayName) {
        super(server, level, profile, clientInformation);
        this.playerId = playerId;
        this.displayName = (displayName == null || displayName.isBlank()) ? playerId : displayName;
        this.capabilitySet = new CapabilitySet(playerId, CapabilityRegistry.global());
        this.capabilitySet.setTaskFinishListener((pid, completed, eventData) ->
                com.angelavatar.mods.bridge.BridgeManager.recordTaskResult(pid, eventData));
        this.seenCredits = true;
    }

    @Override
    public net.minecraft.network.chat.Component getDisplayName() {
        return net.minecraft.network.chat.Component.literal(this.displayName);
    }

    @Override
    public net.minecraft.network.chat.Component getTabListDisplayName() {
        return net.minecraft.network.chat.Component.literal(this.displayName);
    }

    @Override
    public void sendChatMessage(net.minecraft.network.chat.OutgoingChatMessage message,
                                boolean filter,
                                net.minecraft.network.chat.ChatType.Bound bound) {
        super.sendChatMessage(message, filter, bound);
        if (bound == null || message == null || message.content() == null) {
            return;
        }
        boolean isWhisper = bound.chatType().is(net.minecraft.network.chat.ChatType.MSG_COMMAND_INCOMING);
        boolean isTeamMsg = bound.chatType().is(net.minecraft.network.chat.ChatType.TEAM_MSG_COMMAND_INCOMING);
        if (!isWhisper && !isTeamMsg) {
            return;
        }
        String text = message.content().getString();
        if (text == null || text.isBlank()) {
            return;
        }
        String senderName = bound.name() != null ? bound.name().getString() : "";
        var srv = this.level().getServer();
        ServerPlayer senderPlayer = (srv != null && !senderName.isBlank())
                ? srv.getPlayerList().getPlayerByName(senderName)
                : null;
        if (srv != null && message instanceof net.minecraft.network.chat.OutgoingChatMessage.Player signed) {
            senderPlayer = srv.getPlayerList().getPlayer(signed.message().sender());
        }
        if (senderPlayer == this) {
            return;
        }
        if (senderPlayer instanceof AngelFakePlayer avatar) {
            // 原版 /msg 也走协作围栏，/teammsg 不另开假人广播通道。
            if (isWhisper) com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.forwardWhisper(avatar, this, text);
            return;
        }
        com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.onHumanChat();
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("sender_name", senderName.isBlank() ? "Server" : senderName);
        if (senderPlayer != null) {
            data.put("sender_id", senderPlayer.getUUID().toString());
        }
        data.put("sender_is_avatar", false);
        data.put("text", text);
        data.put("channel", isWhisper ? "whisper" : "team");
        data.put("target_player", this.displayName);
        com.angelavatar.mods.bridge.BridgeManager.sendGameEvent(this.playerId,
                EventSignal.of(isWhisper ? EventRegistry.CHAT_WHISPER : EventRegistry.CHAT_TEAM, data));
    }

    public String getPlayerId() {
        return this.playerId;
    }

    public CapabilitySet getCapabilitySet() {
        return this.capabilitySet;
    }

    public AvatarRuntimeContext createRuntimeContext() {
        return new AvatarRuntimeContext() {
            @Override
            public String playerId() {
                return AngelFakePlayer.this.playerId;
            }

            @Override
            public long gameTime() {
                return AngelFakePlayer.this.level().getGameTime();
            }

            @Override
            public AngelFakePlayer fakePlayer() {
                return AngelFakePlayer.this;
            }

            @Override
            public CapabilitySet capabilitySet() {
                return AngelFakePlayer.this.capabilitySet;
            }
        };
    }

    public void setHome(Vec3 home) {
        this.home = home;
    }

    public Vec3 getHome() {
        return this.home;
    }

    /** 记录来自原版攻击击退/爆炸等服务端速度包的待应用动量。 */
    public void queueExternalMotion(Vec3 motion) {
        if (motion != null) {
            this.pendingExternalMotion = motion;
        }
    }

    @Override
    public void tick() {
        if (this.pendingExternalMotion != null) {
            this.setDeltaMovement(this.pendingExternalMotion);
            this.pendingExternalMotion = null;
            this.hurtMarked = false;
        }
        if (this.tickCount % 10 == 0) {
            if (!this.isPassenger()) {
                this.connection.resetPosition();
            }
            this.level().getChunkSource().move(this);
        }
        try {
            long gameTime = this.level().getGameTime();
            AvatarRuntimeContext rtCtx = createRuntimeContext();
            // P17：苦力怕举盾反射降频到 4 tick 轮询，减少无意义的 stop/submit 与日志脉冲
            if (this.tickCount % 4 == 0) {
                com.angelavatar.mods.capability.modules.SurvivalReflex.tickCreeperShieldReflex(this);
            }
            this.capabilitySet.tick(gameTime, rtCtx);
            // 完全空闲时按 behavior.yml 的 idle_fidget 间隔、概率与窗口触发待机翻找小动作（IDLE 最低优先级通道）
            var beh = com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(this.playerId);
            if (beh.idleFidgetEnabled() && this.isAlive() && !this.isUsingItem() && !this.isPassenger() && !this.isSleeping()
                    && this.capabilitySet.runtime().currentTasks().isEmpty()
                    && this.capabilitySet.runtime().taskQueue().isEmpty()) {
                int minGap = beh.idleFidgetIntervalMinTicks();
                int span = Math.max(1, beh.idleFidgetIntervalMaxTicks() - minGap + 1);
                if (this.nextIdleFidgetTick <= 0L) {
                    this.nextIdleFidgetTick = gameTime + minGap + this.getRandom().nextInt(span);
                } else if (gameTime >= this.nextIdleFidgetTick) {
                    this.nextIdleFidgetTick = gameTime + minGap + this.getRandom().nextInt(span);
                    if (this.getRandom().nextDouble() < beh.idleFidgetChance()) {
                        this.capabilitySet.execute(
                                com.angelavatar.mods.capability.modules.SocialCapabilities.IDLE_FIDGET,
                                java.util.Map.of(),
                                rtCtx
                        );
                    }
                }
            } else if (!this.capabilitySet.runtime().currentTasks().isEmpty()) {
                int minGap = beh.idleFidgetIntervalMinTicks();
                int span = Math.max(1, beh.idleFidgetIntervalMaxTicks() - minGap + 1);
                this.nextIdleFidgetTick = gameTime + minGap + this.getRandom().nextInt(span);
            }
            if (isAlive() && !isSleeping() && !isChangingDimension()) {
                visionTurn.tick(gameTime, capabilitySet.runtime().lastLookTick());
            } else {
                visionTurn.cancel();
            }
        } catch (RuntimeException e) {
            visionTurn.cancel();
            LOGGER.warn("假人 {} 能力调度 tick 异常：{}", this.playerId, e.toString());
        }
        if (this.isChangingDimension()) {
            // 假人无真实客户端回传移动/传送确认包，切维度后需主动清除 isChangingDimension，
            // 否则 portalCooldown 永久冻结（无法再进传送门）且假人永久处于切维度无敌状态。
            this.hasChangedDimension();
        }
        double preTickX = this.getX();
        double preTickY = this.getY();
        double preTickZ = this.getZ();
        var preTickDim = this.level().dimension();
        try {
            super.tick();
            this.doTick();
        } catch (RuntimeException e) {
            // 假人没有真实客户端，容忍单人逻辑中的空指针。
            LOGGER.warn("假人 {} tick 异常：{}", this.getGameProfile().name(), e.toString());
        }
        // 原版仅在收到客户端移动包时更新 lastKnownClientMovement 并调用 checkMovementStatistics / checkRidingStatistics，
        // 假人需按单 tick 实际位移补齐（过滤瞬移/切维度大跳变），以恢复疾跑/游泳饱食度消耗与投掷物速度继承。
        if (this.level().dimension() == preTickDim) {
            double dx = this.getX() - preTickX;
            double dy = this.getY() - preTickY;
            double dz = this.getZ() - preTickZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 0.0D && distSq < 100.0D) {
                this.setKnownMovement(new Vec3(dx, dy, dz));
                if (this.isPassenger()) {
                    this.checkRidingStatistics(dx, dy, dz);
                } else {
                    this.checkMovementStatistics(dx, dy, dz);
                }
            } else {
                this.setKnownMovement(Vec3.ZERO);
            }
        } else {
            this.setKnownMovement(Vec3.ZERO);
        }
        autoSaveInventoryIfNeeded();
    }

    /** 定时或背包变更防抖后将假人玩家数据与位置落盘，避免服务端意外崩溃丢失背包。 */
    private void autoSaveInventoryIfNeeded() {
        long gameTime = this.level().getGameTime();
        int changeCount = this.getInventory().getTimesChanged();
        if (this.lastSavedInvChangeCount < 0) {
            this.lastSavedInvChangeCount = changeCount;
            this.lastAutoSaveTick = gameTime;
            return;
        }
        if (changeCount != this.lastSavedInvChangeCount && this.invDirtySinceTick < 0L) {
            this.invDirtySinceTick = gameTime;
        }
        boolean dirtyDue = this.invDirtySinceTick >= 0L && (gameTime - this.invDirtySinceTick) >= INV_DIRTY_DEBOUNCE_TICKS;
        boolean periodicDue = (gameTime - this.lastAutoSaveTick) >= AUTO_SAVE_INTERVAL_TICKS;
        if (!dirtyDue && !periodicDue) {
            return;
        }
        MinecraftServer server = this.level().getServer();
        if (server == null) {
            return;
        }
        try {
            server.getPlayerList().getPlayerIo().save(this);
            AvatarStateStore.savePose(server, this);
            this.lastSavedInvChangeCount = changeCount;
            this.invDirtySinceTick = -1L;
            this.lastAutoSaveTick = gameTime;
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 自动落盘失败：{}", this.playerId, e.toString());
        }
    }

    /**
     * P08 加固：死亡落盘强制清洗（拍板口径）。
     *
     * <p>假人死亡后实体会在下一 tick 被移除并重建；如果把死亡瞬间的状态写进 playerdata，
     * 重建时会原样载回，形成"复活即死"的死循环。这里在<b>写盘前</b>把死亡态洗干净：
     * 生命值抬到 1、死亡/受击计时归零、落差归零、药水效果清空、速度归零。
     *
     * <p>只在实体已死亡（Health ≤ 0）时清洗。活着时每 600 tick（30 秒）有一次自动落盘，
     * 无条件清 buff 会把正常玩法中的药水效果每 30 秒抹掉一次。
     */
    @Override
    public void saveWithoutId(net.minecraft.world.level.storage.ValueOutput output) {
        sanitizeDeathStateForPersistence();
        super.saveWithoutId(output);
    }

    private void sanitizeDeathStateForPersistence() {
        if (this.getHealth() > 0.0F) {
            return;
        }
        this.setHealth(1.0F);
        this.deathTime = 0;
        this.hurtTime = 0;
        this.invulnerableTime = 0;
        this.resetFallDistance();
        this.fallDistance = 0.0F;
        this.setDeltaMovement(0.0D, 0.0D, 0.0D);
        this.removeAllEffects();
    }

    @Override
    public void die(DamageSource source) {
        visionTurn.cancel();
        this.capabilitySet.runtime().stopAll(this.capabilitySet, createRuntimeContext(), "假人死亡");
        boolean keepInv = com.angelavatar.mods.config.AvatarConfig.effectiveKeepInventoryOnDeath(this.playerId);
        java.util.List<net.minecraft.world.item.ItemStack> savedSlots = null;
        if (keepInv) {
            var inv = this.getInventory();
            savedSlots = new java.util.ArrayList<>(inv.getContainerSize());
            for (int i = 0; i < inv.getContainerSize(); i++) {
                savedSlots.add(inv.getItem(i).copy());
            }
            inv.clearContent();
        }
        super.die(source);
        // 交由服务端下一 tick 移除旧死亡实体并重建全新 entityId 的假人实例，
        // 彻底避免客户端因收到 ENTITY_DIE(3) 事件导致同 entityId 假人无法再次被准星命中。
        var server = this.level().getServer();
        final java.util.List<net.minecraft.world.item.ItemStack> toRestore = savedSlots;
        final Vec3 respawnHome = this.home;
        if (server != null) {
            server.execute(() -> FakeAvatarSpawner.respawnAfterDeath(server, this, respawnHome, toRestore));
        }
        LOGGER.info("假人 {} 已死亡，正在执行实体重建复活。", this.getGameProfile().name());
    }

    private long lastTpaNoticeMs = 0L;

    @Override
    public void sendSystemMessage(net.minecraft.network.chat.Component message, boolean overlay) {
        super.sendSystemMessage(message, overlay);
        if (overlay || message == null) {
            return;
        }
        String notice = extractTpaNotice(message);
        if (notice == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - this.lastTpaNoticeMs < 2000L) {
            return;
        }
        this.lastTpaNoticeMs = now;
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("sender_name", "System");
        data.put("sender_id", "system");
        data.put("text", "[TPA提示] " + notice);
        data.put("channel", "system");
        com.angelavatar.mods.bridge.BridgeManager.sendGameEvent(this.playerId, EventSignal.of(EventRegistry.CHAT_TPA, data));
    }

    private static String extractTpaNotice(net.minecraft.network.chat.Component root) {
        String translated = findTpaTranslatable(root);
        if (translated != null) {
            return translated;
        }
        String text = root.getString();
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        // 排除普通公屏聊天（<Name> ...）与 Brigadier 语法报错（...<--[HERE]），避免自我回环
        if (trimmed.startsWith("<") || trimmed.contains("<--[HERE]")) {
            return null;
        }
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        // 仅转发“收到新的传送请求”类提示，过滤过期/取消/已接受/已拒绝等结果播报
        if (lower.contains("expired") || lower.contains("cancelled") || lower.contains("denied")
                || lower.contains("accepted") || trimmed.contains("已过期") || trimmed.contains("已取消")) {
            return null;
        }
        boolean isIncoming = lower.contains("wants to teleport to you")
                || lower.contains("wants you to teleport to them")
                || lower.contains("sent you a tpa")
                || lower.contains("has requested to teleport")
                || (lower.contains("/tpaaccept") && !lower.contains("usage"))
                || (lower.contains("/tpaccept") && !lower.contains("usage"));
        return isIncoming ? trimmed : null;
    }

    private static String findTpaTranslatable(net.minecraft.network.chat.Component comp) {
        if (comp.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc) {
            String key = tc.getKey();
            Object[] args = tc.getArgs();
            String sender = (args != null && args.length > 0 && args[0] != null)
                    ? (args[0] instanceof net.minecraft.network.chat.Component c ? c.getString() : String.valueOf(args[0]))
                    : "某位玩家";
            if ("tpa_anywhere.incoming.tpa".equals(key)) {
                return sender + " 请求传送到你这里（可使用 tpa_respond 决定同意或拒绝）。";
            }
            if ("tpa_anywhere.incoming.here".equals(key)) {
                return sender + " 请求你传送到他那里（可使用 tpa_respond 决定同意或拒绝）。";
            }
        }
        for (net.minecraft.network.chat.Component sibling : comp.getSiblings()) {
            String found = findTpaTranslatable(sibling);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    @Override
    public ServerPlayer teleport(net.minecraft.world.level.portal.TeleportTransition transition) {
        ServerPlayer result = super.teleport(transition);
        if (result instanceof AngelFakePlayer moved) {
            com.angelavatar.mods.bridge.BridgeManager.markTeleported(moved.getPlayerId());
        }
        if (result instanceof AngelFakePlayer fp && fp.isChangingDimension()) {
            fp.hasChangedDimension();
        }
        return result;
    }

    @Override
    public void showEndCredits() {
        // 假人无客户端界面，不进入终末之诗等待确认，直接标记已看并允许末地返回传送门切回主世界。
        this.seenCredits = true;
    }

    @Override
    public boolean isClientAuthoritative() {
        // 假人没有真实客户端，由服务端权威模拟移动、重力、fallDistance 累计与摔落伤害。
        return false;
    }

    @Override
    public String getIpAddress() {
        return "127.0.0.1";
    }
}
