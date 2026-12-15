package com.angelavatar.mods.command;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.angelavatar.mods.compat.model.ModelLoaderBridge;
import com.angelavatar.mods.compat.model.ModelLoaderBridges;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;


import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/**
 * 假人统一指令入口（默认 OP2 管理员权限）。
 *
 * <ul>
 *   <li>{@code /angela config list|reload|set <key> <value>}：查看、重载或动态修改全局配置。</li>
 *   <li>{@code /angela set <player_id> apply_model [model_name]}：为假人应用配置中（或临时指定）的 YSM 模型。</li>
 *   <li>{@code /angela set <player_id> online|offline}：手动上线或下线假人。</li>
 *   <li>{@code /angela set <player_id> bridge status|reconnect}：查看或重连 WS 桥接。</li>
 *   <li>{@code /angela set <player_id> <action> <act> [args...]}：触发、中止、启停或查询假人能力。</li>
 * </ul>
 */
public final class AngelAvatarCommands {

    public static final int DEFAULT_PERMISSION_LEVEL = 2;

    private static final List<String> CONFIG_KEYS = List.of(
            "health_limit", "enable_pvp", "invulnerable", "idle_dura_minu",
            "keep_inventory_on_death", "telemetry.debug"
    );
    private static final List<String> ACT_VALUES = List.of("act", "stop", "enable", "disable", "status");

    private static final SuggestionProvider<CommandSourceStack> PLAYER_ID_SUGGESTIONS = (ctx, builder) -> {
        Set<String> ids = new LinkedHashSet<>();
        for (ModelEntry m : AvatarConfig.models) {
            ids.add(m.playerId());
        }
        for (AngelFakePlayer p : AvatarManager.all()) {
            ids.add(p.getPlayerId());
        }
        return SharedSuggestionProvider.suggest(ids, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> ACTION_SUGGESTIONS = (ctx, builder) -> {
        Set<String> actions = new LinkedHashSet<>();
        for (Capability cap : CapabilityRegistry.global().all()) {
            actions.add(cap.name());
        }
        return SharedSuggestionProvider.suggest(actions, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> ACT_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(ACT_VALUES, builder);

    private static final SuggestionProvider<CommandSourceStack> CONFIG_KEY_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(CONFIG_KEYS, builder);

    private static final SuggestionProvider<CommandSourceStack> MODEL_NAME_SUGGESTIONS = (ctx, builder) -> {
        try {
            var names = ModelLoaderBridges.active().listAvailableModels(ctx.getSource().getServer());
            return SharedSuggestionProvider.suggest(names, builder);
        } catch (Throwable ignored) {
            return builder.buildFuture();
        }
    };

    private static final int MODELS_PAGE_SIZE = 10;

    private AngelAvatarCommands() {
    }

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("angela")
                        .requires(source -> source.permissions().hasPermission(
                                net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.literal("ui")
                                .executes(ctx -> {
                                    var player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        ctx.getSource().sendFailure(Component.literal("请以在线 OP2 玩家身份执行 /angela ui 打开图形配置界面。"));
                                        return 0;
                                    }
                                    com.angelavatar.mods.network.AngelNetwork.sendSnapshotTo(player, 0, "");
                                    return 1;
                                }))
                        .then(Commands.literal("debug")
                                .then(Commands.literal("chat")
                                        .then(Commands.argument("sender", StringArgumentType.word())
                                                .then(Commands.argument("message", StringArgumentType.greedyString())
                                                        .executes(AngelAvatarCommands::debugChat)))))
                        .then(Commands.literal("models")
                                .executes(ctx -> listModels(ctx, 1))
                                .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                        .executes(ctx -> listModels(ctx, IntegerArgumentType.getInteger(ctx, "page")))))
                        .then(Commands.literal("config")
                                .then(Commands.literal("list")
                                        .executes(AngelAvatarCommands::configList))
                                .then(Commands.literal("reload")
                                        .executes(AngelAvatarCommands::configReload))
                                .then(Commands.literal("set")
                                        .then(Commands.argument("key", StringArgumentType.word())
                                                .suggests(CONFIG_KEY_SUGGESTIONS)
                                                .then(Commands.argument("value", StringArgumentType.word())
                                                        .executes(AngelAvatarCommands::configSet)))))
                        .then(Commands.literal("set")
                                .then(Commands.argument("player_id", StringArgumentType.word())
                                        .suggests(PLAYER_ID_SUGGESTIONS)
                                        .then(Commands.literal("apply_model")
                                                .executes(ctx -> applyModel(ctx, ""))
                                                .then(Commands.argument("model_name", StringArgumentType.greedyString())
                                                        .suggests(MODEL_NAME_SUGGESTIONS)
                                                        .executes(ctx -> applyModel(
                                                                ctx, StringArgumentType.getString(ctx, "model_name")))))
                                        .then(Commands.literal("online")
                                                .executes(AngelAvatarCommands::bringOnline))
                                        .then(Commands.literal("offline")
                                                .executes(AngelAvatarCommands::takeOffline))
                                        .then(Commands.literal("bridge")
                                                .then(Commands.literal("status")
                                                        .executes(AngelAvatarCommands::bridgeStatus))
                                                .then(Commands.literal("reconnect")
                                                        .executes(AngelAvatarCommands::bridgeReconnect)))
                                        .then(Commands.argument("action", StringArgumentType.word())
                                                .suggests(ACTION_SUGGESTIONS)
                                                .then(Commands.argument("act", StringArgumentType.word())
                                                        .suggests(ACT_SUGGESTIONS)
                                                        .executes(ctx -> handleActionCommand(ctx, ""))
                                                        .then(Commands.argument("args", StringArgumentType.greedyString())
                                                                .executes(ctx -> handleActionCommand(
                                                                        ctx, StringArgumentType.getString(ctx, "args")))))))));
    }

    /** 将解析好的 {@link AvatarCommand} 分发到目标假人的 {@link CapabilitySet}。 */
    public static CapabilityResult dispatch(AvatarCommand command) {
        AngelFakePlayer player = AvatarManager.findByPlayerId(command.playerId()).orElse(null);
        if (player == null) {
            return CapabilityResult.rejected("未找到在线假人实例: " + command.playerId());
        }
        return dispatchTo(command, player.getCapabilitySet(), player.createRuntimeContext());
    }

    /** 直接向指定 {@link CapabilitySet} 分发指令（便于单元测试不依赖在线实体）。 */
    public static CapabilityResult dispatchTo(AvatarCommand command, CapabilitySet set, AvatarRuntimeContext ctx) {
        CapabilityResult result = switch (command.act()) {
            case ACT -> set.executeByAction(command.action(), command.args(), ctx);
            case STOP -> set.stopByAction(command.action(), ctx);
            case ENABLE -> set.setEnabledByAction(command.action(), true, ctx);
            case DISABLE -> set.setEnabledByAction(command.action(), false, ctx);
            case STATUS -> set.statusByAction(command.action(), ctx.gameTime());
        };
        return result;
    }

    private static int handleActionCommand(CommandContext<CommandSourceStack> context, String rawArgs) {
        String playerId = StringArgumentType.getString(context, "player_id");
        String action = StringArgumentType.getString(context, "action");
        String actRaw = StringArgumentType.getString(context, "act");

        AvatarCommand.Act act;
        try {
            act = AvatarCommand.Act.parse(actRaw);
        } catch (IllegalArgumentException e) {
            context.getSource().sendFailure(Component.literal(e.getMessage()));
            return 0;
        }

        Map<String, Object> parsedArgs = Map.of();
        if (rawArgs != null && !rawArgs.isBlank()) {
            if (act != AvatarCommand.Act.ACT) {
                context.getSource().sendFailure(Component.literal("仅 act=act 允许附带额外参数。"));
                return 0;
            }
            try {
                parsedArgs = CommandArgsParser.parse(rawArgs);
            } catch (IllegalArgumentException e) {
                context.getSource().sendFailure(Component.literal(e.getMessage()));
                return 0;
            }
        }

        AvatarCommand command = new AvatarCommand(
                playerId, action, act, parsedArgs,
                AvatarCommand.Source.MINECRAFT_COMMAND, DEFAULT_PERMISSION_LEVEL);
        CapabilityResult result = dispatch(command);
        if (result.isOk() && (act == AvatarCommand.Act.ENABLE || act == AvatarCommand.Act.DISABLE)) {
            BridgeManager.notifyCapabilitiesChanged(playerId);
        }
        if (result.isOk() || result.status() == CapabilityResult.Status.CANCELLED) {
            context.getSource().sendSuccess(() -> Component.literal(result.message()), false);
            return Command.SINGLE_SUCCESS;
        }
        context.getSource().sendFailure(Component.literal(result.message()));
        return 0;
    }

    private static int applyModel(CommandContext<CommandSourceStack> context, String overrideModelName) {
        ModelLoaderBridge bridge = ModelLoaderBridges.active();
        if (!bridge.isAvailable()) {
            context.getSource().sendFailure(Component.literal(
                    "当前服务端未安装可选 3D 模型加载器（Yes Steve Model / Fox Model Loader），假人将保持 2D 皮肤渲染。"));
            return 0;
        }
        String playerId = StringArgumentType.getString(context, "player_id");
        ModelEntry model = AvatarConfig.findByPlayerId(playerId);
        if (model == null) {
            context.getSource().sendFailure(Component.literal("未找到 player_id=" + playerId + " 的假人配置。"));
            return 0;
        }
        String targetModel = (overrideModelName != null && !overrideModelName.isBlank())
                ? overrideModelName.trim()
                : model.ysmModelName();
        if (targetModel.isEmpty()) {
            context.getSource().sendFailure(Component.literal("配置 " + playerId + " 未填写 ysm_model_name，且未指定模型名。"));
            return 0;
        }

        AngelFakePlayer fake = AvatarManager.findByPlayerId(playerId).orElse(null);
        boolean applied = bridge.applyModel(context.getSource(), fake, model, targetModel);
        if (applied) {
            context.getSource().sendSuccess(
                    () -> Component.literal("已通过 " + bridge.backendName() + " 为假人 " + playerId + " 应用模型 " + targetModel + "。"), true);
        } else {
            context.getSource().sendFailure(
                    Component.literal("通过 " + bridge.backendName() + " 应用模型 " + targetModel + " 失败，假人 " + playerId + " 保持现有/2D 皮肤渲染。"));
        }
        return applied ? Command.SINGLE_SUCCESS : 0;
    }

    /** 分页列出当前生效的可选模型加载器（YSM / Fox）服务端可用的全部 3D 模型 ID。 */
    private static int listModels(CommandContext<CommandSourceStack> context, int requestedPage) {
        ModelLoaderBridge bridge = ModelLoaderBridges.active();
        if (!bridge.isAvailable()) {
            context.getSource().sendSuccess(() -> Component.literal(
                    "当前未安装可选 3D 模型加载器（Yes Steve Model / Fox Model Loader），假人使用 2D 皮肤渲染。"), false);
            return Command.SINGLE_SUCCESS;
        }
        List<String> ids;
        try {
            ids = bridge.listAvailableModels(context.getSource().getServer());
        } catch (Throwable e) {
            context.getSource().sendFailure(Component.literal("读取 " + bridge.backendName() + " 模型库失败：" + e.getMessage()));
            return 0;
        }
        if (ids.isEmpty()) {
            context.getSource().sendSuccess(() -> Component.literal(
                    "服务端当前未在 " + bridge.backendName() + " 中发现任何可用模型。"), false);
            return Command.SINGLE_SUCCESS;
        }
        int totalPages = Math.max(1, (ids.size() + MODELS_PAGE_SIZE - 1) / MODELS_PAGE_SIZE);
        int page = Math.max(1, Math.min(requestedPage, totalPages));
        int from = (page - 1) * MODELS_PAGE_SIZE;
        int to = Math.min(ids.size(), from + MODELS_PAGE_SIZE);

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("服务端可用模型 [%s]（第 %d/%d 页，共 %d 个）：\n",
                bridge.backendName(), page, totalPages, ids.size()));
        for (int i = from; i < to; i++) {
            sb.append(String.format("  %d. %s\n", i + 1, ids.get(i)));
        }
        if (page < totalPages) {
            sb.append("输入 /angela models ").append(page + 1).append(" 查看下一页");
        }
        String output = sb.toString().trim();
        context.getSource().sendSuccess(() -> Component.literal(output), false);
        return Command.SINGLE_SUCCESS;
    }

    /** 联调测试用：从控制台/RCON 模拟真实玩家公屏发言并触发 {@code chat} 事件至外部 AI 桥接。 */
    private static int debugChat(CommandContext<CommandSourceStack> context) {
        // P21：仅允许控制台/RCON 使用，玩家执行一律拒绝（防止冒充他人发言）
        if (context.getSource().getEntity() != null) {
            context.getSource().sendFailure(Component.literal("debug chat 仅允许控制台/RCON 使用。"));
            return 0;
        }
        String sender = StringArgumentType.getString(context, "sender").trim();
        String message = StringArgumentType.getString(context, "message").trim();
        if (sender.isEmpty() || message.isEmpty()) {
            context.getSource().sendFailure(Component.literal("sender 与 message 不能为空。"));
            return 0;
        }
        var server = context.getSource().getServer();
        // P21：游戏内前缀明确标注 [DEBUG]，避免玩家误以为是真人发言
        server.getPlayerList().broadcastSystemMessage(Component.literal("[DEBUG][" + sender + "] " + message), false);

        com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.onHumanChat();
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("sender_name", sender);
        data.put("sender_id", UUIDUtil.createOfflinePlayerUUID(sender).toString());
        data.put("sender_is_avatar", false);
        // P21：事件必须能区分"调试冒充"，插件/AI 不得当成本人
        data.put("debug", true);
        data.put("spoofed", true);
        data.put("text", message);
        data.put("channel", "global");
        BridgeManager.broadcastGameEvent(EventSignal.of(EventRegistry.CHAT_DEBUG, data));
        com.angelavatar.mods.AngelAvatarMod.LOGGER.warn(
                "审计：debug chat 冒充 {} 发送消息：{}", sender, message);
        return Command.SINGLE_SUCCESS;
    }

    private static int bridgeStatus(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        var client = BridgeManager.session(playerId).orElse(null);
        if (client == null) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 未配置 AstrBot WS 桥接。"));
            return 0;
        }
        String msg = String.format("假人 %s WS 状态: %s (%s)%s",
                playerId, client.state(), client.mode(),
                client.lastError().isEmpty() ? "" : " | lastError=" + client.lastError());
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int bridgeReconnect(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        var client = BridgeManager.session(playerId).orElse(null);
        if (client == null) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 未配置 AstrBot WS 桥接。"));
            return 0;
        }
        BridgeManager.reconnect(playerId);
        context.getSource().sendSuccess(() -> Component.literal("已触发假人 " + playerId + " 重新连接 AstrBot WS。"), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int bringOnline(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        AvatarConfig.load(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
        BridgeManager.reload();
        ModelEntry model = AvatarConfig.findByPlayerId(playerId);
        if (model == null) {
            context.getSource().sendFailure(Component.literal("未找到 player_id=" + playerId + " 的假人配置。"));
            return 0;
        }
        boolean ok = com.angelavatar.mods.entity.FakeAvatarSpawner.spawnSingle(
                context.getSource().getServer(), model, AvatarConfig.settings.healthLimit());
        if (!ok) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 已在线。"));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal("已上线假人 " + playerId + "。"), true);
        return Command.SINGLE_SUCCESS;
    }

    private static int takeOffline(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        var result = com.angelavatar.mods.entity.FakeAvatarSpawner.despawnWithResult(context.getSource().getServer(), playerId);
        if (!result.despawned()) {
            context.getSource().sendFailure(Component.literal(result.displayName() + " 当前不在线。"));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal(result.displayName() + "已下线"), true);
        if (!result.poseSaved()) {
            context.getSource().sendFailure(Component.literal(result.displayName() + " 存档保存失败，请查看服务端日志。"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int configList(CommandContext<CommandSourceStack> context) {
        var s = AvatarConfig.settings;
        String msg = String.format(
                "当前全局配置：health_limit=%d, enable_pvp=%s, invulnerable=%s, idle_dura_minu=%d, keep_inventory_on_death=%s, telemetry.debug=%s",
                s.healthLimit(), s.enablePvp(), s.invulnerable(), s.idleDuraMinu(), s.keepInventoryOnDeath(),
                AvatarConfig.telemetry.debug()
        );
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int configReload(CommandContext<CommandSourceStack> context) {
        var issues = AvatarConfig.loadWithIssues(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
        BridgeManager.reload();
        syncSettingsToOnlineAvatars();
        if (!issues.isEmpty()) {
            context.getSource().sendFailure(Component.literal("配置重载发现无效项：" + String.join("；", issues)));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal("已重新加载 angelavatar 配置文件并同步至在线假人。"), true);
        return Command.SINGLE_SUCCESS;
    }

    private static int configSet(CommandContext<CommandSourceStack> context) {
        String key = StringArgumentType.getString(context, "key").trim().toLowerCase();
        String raw = StringArgumentType.getString(context, "value").trim();
        var s = AvatarConfig.settings;
        switch (key) {
            case "health_limit" -> {
                int val;
                try {
                    val = Math.max(1, Integer.parseInt(raw));
                } catch (NumberFormatException e) {
                    context.getSource().sendFailure(Component.literal("health_limit 必须为正整数。"));
                    return 0;
                }
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        val, s.enablePvp(), s.invulnerable(), s.idleDuraMinu(), s.keepInventoryOnDeath(), s.compatTeleportEnabled());
            }
            case "enable_pvp" -> {
                boolean b = parseBool(raw);
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        s.healthLimit(), b, s.invulnerable(), s.idleDuraMinu(), s.keepInventoryOnDeath(), s.compatTeleportEnabled());
            }
            case "invulnerable" -> {
                boolean b = parseBool(raw);
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        s.healthLimit(), s.enablePvp(), b, s.idleDuraMinu(), s.keepInventoryOnDeath(), s.compatTeleportEnabled());
            }
            case "idle_dura_minu" -> {
                int val;
                try {
                    val = Math.max(0, Integer.parseInt(raw));
                } catch (NumberFormatException e) {
                    context.getSource().sendFailure(Component.literal("idle_dura_minu 必须为非负整数。"));
                    return 0;
                }
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        s.healthLimit(), s.enablePvp(), s.invulnerable(), val, s.keepInventoryOnDeath(), s.compatTeleportEnabled());
            }
            case "keep_inventory_on_death" -> {
                boolean b = parseBool(raw);
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        s.healthLimit(), s.enablePvp(), s.invulnerable(), s.idleDuraMinu(), b,
                        s.compatTeleportEnabled());
            }
            case "compat_teleport_enabled" -> {
                boolean b = parseBool(raw);
                AvatarConfig.settings = new com.angelavatar.mods.config.ModSettings(
                        s.healthLimit(), s.enablePvp(), s.invulnerable(), s.idleDuraMinu(),
                        s.keepInventoryOnDeath(), b);
            }
            case "telemetry.debug", "debug" -> {
                boolean b = parseBool(raw);
                AvatarConfig.telemetry.setDebug(b);
            }
            default -> {
                context.getSource().sendFailure(Component.literal(
                        "未知配置项：" + key + "（支持 health_limit / enable_pvp / invulnerable / idle_dura_minu / keep_inventory_on_death / compat_teleport_enabled / telemetry.debug）"));
                return 0;
            }
        }
        syncSettingsToOnlineAvatars();
        context.getSource().sendSuccess(() -> Component.literal("已更新配置 " + key + " = " + raw + "（已同步至在线假人）。"), true);
        return Command.SINGLE_SUCCESS;
    }

    private static boolean parseBool(String raw) {
        return "true".equalsIgnoreCase(raw) || "1".equals(raw) || "on".equalsIgnoreCase(raw);
    }

    private static void syncSettingsToOnlineAvatars() {
        var s = AvatarConfig.settings;
        for (AngelFakePlayer fake : AvatarManager.all()) {
            fake.setInvulnerable(s.invulnerable());
            var attr = fake.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (attr != null) {
                attr.setBaseValue(s.healthLimit());
            }
            if (fake.getHealth() > s.healthLimit()) {
                fake.setHealth(s.healthLimit());
            }
        }
    }
}
