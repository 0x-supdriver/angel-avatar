package com.angelavatar.mods.command;

import java.util.Map;
import java.util.UUID;

import com.micaftic.morpher.fakeplayer.FakePlayerAppearanceService;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import com.angelavatar.mods.bridge.AvatarBridgeClient;
import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.capability.AvatarRuntimeContext;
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
 *   <li>{@code /angela <player_id> model}：为假人应用配置中的 YSM 模型。</li>
 *   <li>{@code /angela <player_id> <action> <act> [args...]}：触发、中止、启停或查询假人能力。</li>
 * </ul>
 */
public final class AngelAvatarCommands {

    public static final int DEFAULT_PERMISSION_LEVEL = 2;

    private AngelAvatarCommands() {
    }

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("angela")
                        .requires(source -> source.permissions().hasPermission(
                                net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.argument("player_id", StringArgumentType.word())
                                .then(Commands.literal("model")
                                        .executes(AngelAvatarCommands::applyModel))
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
                                        .then(Commands.argument("act", StringArgumentType.word())
                                                .executes(ctx -> handleActionCommand(ctx, ""))
                                                .then(Commands.argument("args", StringArgumentType.greedyString())
                                                        .executes(ctx -> handleActionCommand(
                                                                ctx, StringArgumentType.getString(ctx, "args"))))))));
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
        return switch (command.act()) {
            case ACT -> set.executeByAction(command.action(), command.args(), ctx);
            case STOP -> set.stopByAction(command.action(), ctx);
            case ENABLE -> set.setEnabledByAction(command.action(), true, ctx);
            case DISABLE -> set.setEnabledByAction(command.action(), false, ctx);
            case STATUS -> set.statusByAction(command.action(), ctx.gameTime());
        };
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

    private static int applyModel(CommandContext<CommandSourceStack> context) {
        ServerPlayer actor = context.getSource().getPlayer();
        if (actor == null) {
            context.getSource().sendFailure(Component.literal("该指令只能由玩家执行。"));
            return 0;
        }
        String playerId = StringArgumentType.getString(context, "player_id");
        ModelEntry model = AvatarConfig.findByPlayerId(playerId);
        if (model == null) {
            context.getSource().sendFailure(Component.literal("未找到 player_id=" + playerId + " 的假人配置。"));
            return 0;
        }
        if (model.ysmModelName().isEmpty()) {
            context.getSource().sendFailure(Component.literal("配置 " + playerId + " 未填写 ysm_model_name。"));
            return 0;
        }

        UUID targetUuid = UUIDUtil.createOfflinePlayerUUID(model.playerId());
        boolean applied = FakePlayerAppearanceService.apply(actor, targetUuid, model.ysmModelName(), "-");
        if (applied) {
            context.getSource().sendSuccess(
                    () -> Component.literal("已为假人 " + playerId + " 应用模型 " + model.ysmModelName() + "。"), true);
        } else {
            context.getSource().sendFailure(
                    Component.literal("应用模型失败，假人 " + playerId + " 保留当前皮肤（已降级）。"));
        }
        return applied ? Command.SINGLE_SUCCESS : 0;
    }

    private static int bridgeStatus(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        AvatarBridgeClient client = BridgeManager.findClient(playerId).orElse(null);
        if (client == null) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 未配置 AstrBot WS 桥接。"));
            return 0;
        }
        String msg = String.format("假人 %s WS 状态: %s (%s)%s",
                playerId, client.state(), client.wsUri(),
                client.lastError().isEmpty() ? "" : " | lastError=" + client.lastError());
        context.getSource().sendSuccess(() -> Component.literal(msg), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int bridgeReconnect(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
        AvatarBridgeClient client = BridgeManager.findClient(playerId).orElse(null);
        if (client == null) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 未配置 AstrBot WS 桥接。"));
            return 0;
        }
        client.reconnectNow();
        context.getSource().sendSuccess(() -> Component.literal("已触发假人 " + playerId + " 重新连接 AstrBot WS。"), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int bringOnline(CommandContext<CommandSourceStack> context) {
        String playerId = StringArgumentType.getString(context, "player_id");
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
        boolean ok = com.angelavatar.mods.entity.FakeAvatarSpawner.despawn(context.getSource().getServer(), playerId);
        if (!ok) {
            context.getSource().sendFailure(Component.literal("假人 " + playerId + " 当前不在线。"));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal("已下线假人 " + playerId + "（坐标已保存）。"), true);
        return Command.SINGLE_SUCCESS;
    }
}
