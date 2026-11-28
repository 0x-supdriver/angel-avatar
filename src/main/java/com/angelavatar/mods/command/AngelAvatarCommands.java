package com.angelavatar.mods.command;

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

import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;

/** 模型应用指令：仅管理员可执行。 */
public final class AngelAvatarCommands {

    private AngelAvatarCommands() {
    }

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("angelavatar")
                        .requires(source -> source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                        .then(Commands.literal("model")
                                .then(Commands.argument("player_id", StringArgumentType.string())
                                        .executes(AngelAvatarCommands::applyModel))));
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
            context.getSource().sendSuccess(() -> Component.literal("已为假人 " + playerId + " 应用模型 " + model.ysmModelName() + "。"), true);
        } else {
            context.getSource().sendFailure(Component.literal("应用模型失败，假人 " + playerId + " 保留当前皮肤（已降级）。"));
        }
        return applied ? Command.SINGLE_SUCCESS : 0;
    }
}
