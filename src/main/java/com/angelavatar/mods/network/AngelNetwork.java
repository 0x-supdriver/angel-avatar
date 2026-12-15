package com.angelavatar.mods.network;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.config.AvatarBehaviorOverride;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.BehaviorConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.FakeAvatarSpawner;

/**
 * 方案 C 双端原生配置 GUI 网络同步层（0 第三方依赖，服务端所有写入与配置读取均严格校验 OP2 权限）。
 */
public final class AngelNetwork {

    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** 客户端注册的快照接收回调（隔离客户端 Screen 类，防止专用服务端加载客户端类）。 */
    private static volatile Consumer<ConfigSnapshotPayload> clientSnapshotHandler;

    /** 客户端注册的聊天气泡接收回调（隔离客户端渲染类，防止专用服务端加载客户端类）。 */
    private static volatile Consumer<ChatBubblePayload> clientChatBubbleHandler;

    /** 客户端注册的假人背包任务队列快照接收回调。 */
    private static volatile Consumer<TaskQueueSnapshotPayload> clientTaskQueueHandler;

    /** 客户端注册的杀戮光环视觉同步回调（头身同步旋转 + 0.2 格纯视觉悬浮）。 */
    private static volatile Consumer<KillAuraVisualPayload> clientKillAuraVisualHandler;

    private AngelNetwork() {
    }

    public static void setClientSnapshotHandler(Consumer<ConfigSnapshotPayload> handler) {
        clientSnapshotHandler = handler;
    }

    public static void setClientChatBubbleHandler(Consumer<ChatBubblePayload> handler) {
        clientChatBubbleHandler = handler;
    }

    public static void setClientTaskQueueHandler(Consumer<TaskQueueSnapshotPayload> handler) {
        clientTaskQueueHandler = handler;
    }

    public static void setClientKillAuraVisualHandler(Consumer<KillAuraVisualPayload> handler) {
        clientKillAuraVisualHandler = handler;
    }

    /** 统一 OP2（GameMaster）权限校验。 */
    public static boolean isOp2(ServerPlayer player) {
        return player != null && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    // ==================== S2C：配置快照 ====================

    public record ConfigSnapshotPayload(
            boolean isOp2,
            int focusTab,
            String focusPlayerId,
            String commonJson,
            String globalBehaviorJson,
            String telemetryJson,
            String overrideJson,
            String modelsJson, String networkJson, String listenerStatus, String connectedIds
    ) implements CustomPacketPayload {

        public static final Type<ConfigSnapshotPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "config_snapshot"));

        public static final StreamCodec<FriendlyByteBuf, ConfigSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeBoolean(p.isOp2());
                            buf.writeVarInt(p.focusTab());
                            buf.writeUtf(p.focusPlayerId(), 128);
                            buf.writeUtf(p.commonJson(), 65536);
                            buf.writeUtf(p.globalBehaviorJson(), 65536);
                            buf.writeUtf(p.telemetryJson(), 65536);
                            buf.writeUtf(p.overrideJson(), 65536);
                            buf.writeUtf(p.modelsJson(), 65536);
                            buf.writeUtf(p.networkJson(), 65536);
                            buf.writeUtf(p.listenerStatus(), 512);
                            buf.writeUtf(p.connectedIds(), 65536);
                        },
                        buf -> new ConfigSnapshotPayload(
                                buf.readBoolean(),
                                buf.readVarInt(),
                                buf.readUtf(128),
                                buf.readUtf(65536),
                                buf.readUtf(65536),
                                buf.readUtf(65536),
                                buf.readUtf(65536),
                                buf.readUtf(65536), buf.readUtf(65536), buf.readUtf(512), buf.readUtf(65536)
                        )
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== C2S：请求打开/刷新配置界面 ====================

    public record RequestConfigPayload(int focusTab, String focusPlayerId) implements CustomPacketPayload {

        public static final Type<RequestConfigPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "request_config"));

        public static final StreamCodec<FriendlyByteBuf, RequestConfigPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, RequestConfigPayload::focusTab,
                        ByteBufCodecs.STRING_UTF8, RequestConfigPayload::focusPlayerId,
                        RequestConfigPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== C2S：保存配置（强制 OP2 校验） ====================

    public record SaveConfigPayload(String kind, String targetPlayerId, String jsonPayload) implements CustomPacketPayload {

        public static final String KIND_NETWORK = "network";
        public static final String KIND_COMMON = "common";
        public static final String KIND_GLOBAL = "global";
        public static final String KIND_TELEMETRY = "telemetry";
        public static final String KIND_OVERRIDE = "override";
        public static final String KIND_MODEL_UPSERT = "model_upsert";
        public static final String KIND_MODEL_SAVE = "model_save";
        public static final String KIND_MODEL_ONLINE = "model_online";
        public static final String KIND_MODEL_REFRESH_SKIN = "model_refresh_skin";
        public static final String KIND_MODEL_DELETE = "model_delete";
        public static final String KIND_MODEL_OFFLINE = "model_offline";

        public static final Type<SaveConfigPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "save_config"));

        public static final StreamCodec<FriendlyByteBuf, SaveConfigPayload> STREAM_CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.STRING_UTF8, SaveConfigPayload::kind,
                        ByteBufCodecs.STRING_UTF8, SaveConfigPayload::targetPlayerId,
                        ByteBufCodecs.STRING_UTF8, SaveConfigPayload::jsonPayload,
                        SaveConfigPayload::new
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== S2C：假人头顶体像素聊天气泡 ====================

    public record ChatBubblePayload(
            int entityId,
            String text,
            int durationTicks
    ) implements CustomPacketPayload {

        public static final Type<ChatBubblePayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "chat_bubble"));

        public static final StreamCodec<FriendlyByteBuf, ChatBubblePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarInt(p.entityId());
                            buf.writeUtf(p.text(), 256);
                            buf.writeVarInt(p.durationTicks());
                        },
                        buf -> new ChatBubblePayload(
                                buf.readVarInt(),
                                buf.readUtf(256),
                                buf.readVarInt()
                        )
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== S2C：假人背包原语任务队列快照 ====================

    public record TaskQueueSnapshotPayload(
            int containerId,
            String avatarPlayerId,
            List<String> runningTasks,
            List<String> queuedTasks
    ) implements CustomPacketPayload {

        public static final Type<TaskQueueSnapshotPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "task_queue_snapshot"));

        public static final StreamCodec<FriendlyByteBuf, TaskQueueSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarInt(p.containerId());
                            buf.writeUtf(p.avatarPlayerId(), 64);
                            writeStringList(buf, p.runningTasks());
                            writeStringList(buf, p.queuedTasks());
                        },
                        buf -> new TaskQueueSnapshotPayload(
                                buf.readVarInt(),
                                buf.readUtf(64),
                                readStringList(buf),
                                readStringList(buf)
                        )
                );

        private static void writeStringList(FriendlyByteBuf buf, List<String> list) {
            int n = Math.min(list.size(), 64);
            buf.writeVarInt(n);
            for (int i = 0; i < n; i++) {
                String s = list.get(i);
                buf.writeUtf(s == null ? "" : (s.length() > 160 ? s.substring(0, 159) + "…" : s), 160);
            }
        }

        private static List<String> readStringList(FriendlyByteBuf buf) {
            int n = Math.max(0, Math.min(buf.readVarInt(), 64));
            List<String> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(buf.readUtf(160));
            }
            return List.copyOf(out);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== S2C：杀戮光环视觉同步 ====================

    public record KillAuraVisualPayload(
            int entityId,
            boolean active,
            float spinSpeed,
            float baseYaw,
            int durationTicks
    ) implements CustomPacketPayload {

        public static final Type<KillAuraVisualPayload> TYPE =
                new Type<>(Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "kill_aura_visual"));

        public static final StreamCodec<FriendlyByteBuf, KillAuraVisualPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            buf.writeVarInt(p.entityId());
                            buf.writeBoolean(p.active());
                            buf.writeFloat(p.spinSpeed());
                            buf.writeFloat(p.baseYaw());
                            buf.writeVarInt(p.durationTicks());
                        },
                        buf -> new KillAuraVisualPayload(
                                buf.readVarInt(),
                                buf.readBoolean(),
                                buf.readFloat(),
                                buf.readFloat(),
                                buf.readVarInt()
                        )
                );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ==================== 注册与路由 ====================

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("2");
        registrar.playToClient(
                ConfigSnapshotPayload.TYPE,
                ConfigSnapshotPayload.STREAM_CODEC,
                AngelNetwork::handleConfigSnapshotClient
        );
        registrar.playToClient(
                ChatBubblePayload.TYPE,
                ChatBubblePayload.STREAM_CODEC,
                AngelNetwork::handleChatBubbleClient
        );
        registrar.playToClient(
                TaskQueueSnapshotPayload.TYPE,
                TaskQueueSnapshotPayload.STREAM_CODEC,
                AngelNetwork::handleTaskQueueClient
        );
        registrar.playToClient(
                KillAuraVisualPayload.TYPE,
                KillAuraVisualPayload.STREAM_CODEC,
                AngelNetwork::handleKillAuraVisualClient
        );
        registrar.playToServer(
                RequestConfigPayload.TYPE,
                RequestConfigPayload.STREAM_CODEC,
                AngelNetwork::handleRequestConfigServer
        );
        registrar.playToServer(
                SaveConfigPayload.TYPE,
                SaveConfigPayload.STREAM_CODEC,
                AngelNetwork::handleSaveConfigServer
        );
    }

    /** 服务端在假人发言时向追踪该假人的玩家（或私聊目标）下发头顶聊天气泡。 */
    public static void broadcastChatBubble(ServerPlayer speaker, ServerPlayer privateTarget, String text) {
        if (speaker == null || text == null || text.isBlank()) {
            return;
        }
        String trimmed = text.trim();
        if (trimmed.length() > 160) {
            trimmed = trimmed.substring(0, 159) + "…";
        }
        int durationTicks = Math.max(80, Math.min(200, 60 + trimmed.length() * 3));
        ChatBubblePayload payload = new ChatBubblePayload(speaker.getId(), trimmed, durationTicks);
        try {
            if (privateTarget != null) {
                PacketDistributor.sendToPlayer(privateTarget, payload);
            } else {
                PacketDistributor.sendToPlayersTrackingEntity(speaker, payload);
            }
        } catch (RuntimeException ignored) {
            // 离线单元测试环境无网络上下文时安全跳过
        }
    }

    /** 服务端向指定 OP2 玩家下发最新配置快照以打开或刷新 GUI。 */
    public static void sendSnapshotTo(ServerPlayer player, int focusTab, String focusPlayerId) {
        if (!isOp2(player)) {
            player.sendSystemMessage(Component.literal("§c[AngelAvatar] 仅 OP2 管理员可打开或修改模组配置。"));
            return;
        }
        String focus = focusPlayerId != null ? focusPlayerId : "";
        AvatarBehaviorOverride ov = focus.isEmpty()
                ? new AvatarBehaviorOverride()
                : AvatarConfig.getOverrideOrEmpty(focus);
        ConfigSnapshotPayload payload = new ConfigSnapshotPayload(
                true,
                focusTab,
                focus,
                GSON.toJson(AvatarConfig.settings),
                GSON.toJson(AvatarConfig.behavior),
                GSON.toJson(AvatarConfig.telemetry.toSnapshotDto()),
                GSON.toJson(ov),
                GSON.toJson(AvatarConfig.models), GSON.toJson(AvatarConfig.network), BridgeManager.listenerStatus(),
                AvatarConfig.models.stream().filter(m -> BridgeManager.isConnected(m.playerId()))
                        .map(ModelEntry::playerId).collect(java.util.stream.Collectors.joining(","))
        );
        PacketDistributor.sendToPlayer(player, payload);
    }

    private static void handleConfigSnapshotClient(ConfigSnapshotPayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Consumer<ConfigSnapshotPayload> handler = clientSnapshotHandler;
            if (handler != null) {
                handler.accept(payload);
            }
        });
    }

    /** 服务端向打开假人背包界面的观察者玩家同步该假人当前运行中与排队中的原语任务列表。 */
    public static void sendTaskQueueSnapshot(
            ServerPlayer viewer,
            int containerId,
            String avatarPlayerId,
            List<String> runningTasks,
            List<String> queuedTasks
    ) {
        if (viewer == null) {
            return;
        }
        try {
            PacketDistributor.sendToPlayer(viewer, new TaskQueueSnapshotPayload(
                    containerId,
                    avatarPlayerId == null ? "" : avatarPlayerId,
                    runningTasks == null ? List.of() : runningTasks,
                    queuedTasks == null ? List.of() : queuedTasks
            ));
        } catch (RuntimeException ignored) {
        }
    }

    /** 服务端向追踪该假人的客户端同步杀戮光环视觉状态（头身同步旋转 + 0.2 格纯视觉悬浮）。 */
    public static void broadcastKillAuraVisual(
            ServerPlayer player, boolean active, float spinSpeed, float baseYaw, int durationTicks) {
        if (player == null) {
            return;
        }
        KillAuraVisualPayload payload = new KillAuraVisualPayload(
                player.getId(), active, spinSpeed, baseYaw, Math.max(0, durationTicks));
        try {
            PacketDistributor.sendToPlayersTrackingEntity(player, payload);
        } catch (RuntimeException ignored) {
            // 离线单元测试环境无网络上下文时安全跳过
        }
    }

    private static void handleKillAuraVisualClient(KillAuraVisualPayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Consumer<KillAuraVisualPayload> handler = clientKillAuraVisualHandler;
            if (handler != null) {
                handler.accept(payload);
            }
        });
    }

    private static void handleChatBubbleClient(ChatBubblePayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Consumer<ChatBubblePayload> handler = clientChatBubbleHandler;
            if (handler != null) {
                handler.accept(payload);
            }
        });
    }

    private static void handleTaskQueueClient(TaskQueueSnapshotPayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Consumer<TaskQueueSnapshotPayload> handler = clientTaskQueueHandler;
            if (handler != null) {
                handler.accept(payload);
            }
        });
    }

    private static void handleRequestConfigServer(RequestConfigPayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sp) {
                if (sp.containerMenu instanceof com.angelavatar.mods.menu.AvatarMenu) {
                    sp.doCloseContainer();
                }
                sendSnapshotTo(sp, payload.focusTab(), payload.focusPlayerId());
            }
        });
    }

    private static boolean saveModel(ServerPlayer sp, String original, ModelEntry entry) {
        var list = new ArrayList<>(AvatarConfig.models);
        String error = AvatarConfig.validateBinding(list, original, entry);
        var old = original.isEmpty() ? null : AvatarConfig.findByPlayerId(original);
        if (!original.isEmpty() && old == null) error = "原假人已不存在，请刷新";
        if (old != null && !original.equals(entry.playerId())
                && com.angelavatar.mods.entity.AvatarManager.findByPlayerId(original).isPresent())
            error = "请先下线假人再修改 Player ID";
        if (error != null) {
            sp.sendSystemMessage(Component.literal("§c" + error));
            return false;
        }
        if (old == null) list.add(entry);
        else list.set(list.indexOf(old), entry);
        AvatarConfig.saveModels(list);
        BridgeManager.reload();
        return true;
    }

    private static void handleSaveConfigServer(SaveConfigPayload payload, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) {
                return;
            }
            if (!isOp2(sp)) {
                sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 权限不足：修改配置需要 OP2 权限。"));
                return;
            }
            MinecraftServer server = sp.level().getServer();
            try {
                switch (payload.kind()) {
                    case SaveConfigPayload.KIND_NETWORK -> {
                        var next = GSON.fromJson(payload.jsonPayload(), com.angelavatar.mods.config.NetworkConfig.class);
                        if (next == null) return;
                        try {
                            AvatarConfig.saveNetwork(next);
                            BridgeManager.reload();
                            sendSnapshotTo(sp, 4, "");
                        } catch (java.io.IOException error) {
                            sp.sendSystemMessage(Component.literal("§c无法写入 network.yml"));
                        }
                    }
                    case SaveConfigPayload.KIND_COMMON -> {
                        com.angelavatar.mods.config.ModSettings next =
                                GSON.fromJson(payload.jsonPayload(), com.angelavatar.mods.config.ModSettings.class);
                        if (next != null) {
                            AvatarConfig.saveCommon(next);
                            for (var fake : com.angelavatar.mods.entity.AvatarManager.all()) {
                                fake.setInvulnerable(next.invulnerable());
                            }
                            sp.sendSystemMessage(Component.literal("§a[AngelAvatar] 通用配置 (common.yml) 已保存并热生效。"));
                            sendSnapshotTo(sp, 0, payload.targetPlayerId());
                        }
                    }
                    case SaveConfigPayload.KIND_GLOBAL -> {
                        BehaviorConfig next = GSON.fromJson(payload.jsonPayload(), BehaviorConfig.class);
                        if (next != null) {
                            AvatarConfig.saveBehavior(next);
                            sp.sendSystemMessage(Component.literal("§a[AngelAvatar] 行为配置 (behavior.yml) 已保存并热生效。"));
                            sendSnapshotTo(sp, 1, payload.targetPlayerId());
                        }
                    }
                    case SaveConfigPayload.KIND_TELEMETRY -> {
                        com.angelavatar.mods.config.TelemetryConfig.SnapshotDto dto =
                                GSON.fromJson(payload.jsonPayload(), com.angelavatar.mods.config.TelemetryConfig.SnapshotDto.class);
                        if (dto != null) {
                            AvatarConfig.saveTelemetry(dto.toConfig());
                            sp.sendSystemMessage(Component.literal("§a[AngelAvatar] 采集配置 (telemetry.yml) 已保存并热生效。"));
                            sendSnapshotTo(sp, 2, payload.targetPlayerId());
                        }
                    }
                    case SaveConfigPayload.KIND_OVERRIDE -> {
                        String pid = payload.targetPlayerId();
                        AvatarBehaviorOverride ov = GSON.fromJson(payload.jsonPayload(), AvatarBehaviorOverride.class);
                        AvatarConfig.saveOverride(pid, ov);
                        boolean cleared = (ov == null || ov.isEmpty());
                        sp.sendSystemMessage(Component.literal(cleared
                                ? "§a[AngelAvatar] 已将假人 " + pid + " 恢复为全部继承全局配置。"
                                : "§a[AngelAvatar] 假人 " + pid + " 的单实例覆盖配置已保存并热生效。"));
                        sendSnapshotTo(sp, 4, pid);
                    }
                    case SaveConfigPayload.KIND_MODEL_UPSERT, SaveConfigPayload.KIND_MODEL_SAVE -> {
                        ModelEntry entry = GSON.fromJson(payload.jsonPayload(), ModelEntry.class);
                        if (entry == null || entry.playerId() == null || entry.playerId().isBlank()) {
                            sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 保存失败：player_id 不能为空。"));
                            return;
                        }
                        if (!saveModel(sp, payload.targetPlayerId(), entry)) return;
                        boolean bringOnline = SaveConfigPayload.KIND_MODEL_UPSERT.equals(payload.kind());
                        if (bringOnline && server != null) {
                            FakeAvatarSpawner.spawn(server, List.of(entry), AvatarConfig.settings.healthLimit());
                        }
                        sp.sendSystemMessage(Component.literal(bringOnline
                                ? "§a[AngelAvatar] 假人 " + entry.displayName() + " (" + entry.playerId() + ") 已保存并即时生效。"
                                : "§a[AngelAvatar] 假人 " + entry.displayName() + " (" + entry.playerId() + ") 配置已保存。"));
                        sendSnapshotTo(sp, 3, entry.playerId());
                    }
                    case SaveConfigPayload.KIND_MODEL_ONLINE -> {
                        String pid = payload.targetPlayerId();
                        ModelEntry entry = AvatarConfig.models.stream()
                                .filter(m -> m.playerId().equals(pid))
                                .findFirst().orElse(null);
                        if (entry == null) {
                            sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 未找到假人 " + pid + " 的配置，请先保存。"));
                            return;
                        }
                        if (server != null) {
                            FakeAvatarSpawner.spawn(server, List.of(entry), AvatarConfig.settings.healthLimit());
                        }
                        sp.sendSystemMessage(Component.literal("§b[AngelAvatar] 假人 " + entry.displayName() + " (" + pid + ") 正在上线。"));
                        sendSnapshotTo(sp, 3, pid);
                    }
                    case SaveConfigPayload.KIND_MODEL_REFRESH_SKIN -> {
                        String pid = payload.targetPlayerId();
                        ModelEntry parsed = (payload.jsonPayload() != null && !payload.jsonPayload().isBlank())
                                ? GSON.fromJson(payload.jsonPayload(), ModelEntry.class) : null;
                        if (parsed != null && parsed.playerId() != null && !parsed.playerId().isBlank()) {
                            pid = parsed.playerId();
                            if (!saveModel(sp, payload.targetPlayerId(), parsed)) return;
                        }
                        final String targetPid = pid;
                        ModelEntry entry = AvatarConfig.models.stream()
                                .filter(m -> m.playerId().equals(targetPid))
                                .findFirst().orElse(null);
                        if (entry == null) {
                            sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 未找到假人 " + targetPid + " 的配置。"));
                            return;
                        }
                        if (server != null && FakeAvatarSpawner.despawn(server, targetPid)) {
                            FakeAvatarSpawner.spawn(server, List.of(entry), AvatarConfig.settings.healthLimit());
                            sp.sendSystemMessage(Component.literal("§d[AngelAvatar] 正在为假人 " + entry.displayName() + " 重新拉取皮肤并刷新实体..."));
                        } else {
                            sp.sendSystemMessage(Component.literal("§7[AngelAvatar] 假人 " + entry.displayName() + " 当前未在线，下次上线时将重新拉取皮肤。"));
                        }
                        sendSnapshotTo(sp, 3, targetPid);
                    }
                    case SaveConfigPayload.KIND_MODEL_DELETE -> {
                        String pid = payload.targetPlayerId();
                        List<ModelEntry> list = new ArrayList<>(AvatarConfig.models);
                        boolean removed = list.removeIf(m -> m.playerId().equals(pid));
                        if (removed) {
                            AvatarConfig.saveModels(list);
                            AvatarConfig.saveOverride(pid, null);
                            if (server != null) {
                                FakeAvatarSpawner.despawn(server, pid);
                            }
                            sp.sendSystemMessage(Component.literal("§e[AngelAvatar] 假人 " + pid + " 已从配置移除并下线。"));
                        }
                        sendSnapshotTo(sp, 3, "");
                    }
                    case SaveConfigPayload.KIND_MODEL_OFFLINE -> {
                        String pid = payload.targetPlayerId();
                        if (pid == null || pid.isBlank()) {
                            sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 下线失败：player_id 不能为空。"));
                            return;
                        }
                        FakeAvatarSpawner.DespawnResult result = server != null
                                ? FakeAvatarSpawner.despawnWithResult(server, pid)
                                : new FakeAvatarSpawner.DespawnResult(false, pid, true);
                        if (result.despawned()) {
                            sp.sendSystemMessage(Component.literal("§e" + result.displayName() + "已下线"));
                            if (!result.poseSaved()) {
                                sp.sendSystemMessage(Component.literal("§c[AngelAvatar] " + result.displayName() + " 存档保存失败，请查看服务端日志。"));
                            }
                        } else {
                            sp.sendSystemMessage(Component.literal("§7" + result.displayName() + " 当前不在线。"));
                        }
                        sendSnapshotTo(sp, 3, pid);
                    }
                    default -> sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 未知的配置保存类型：" + payload.kind()));
                }
            } catch (RuntimeException e) {
                AngelAvatarMod.LOGGER.warn("处理配置保存包异常：{}", e.toString());
                sp.sendSystemMessage(Component.literal("§c[AngelAvatar] 配置保存失败：" + e.getMessage()));
            }
        });
    }
}
