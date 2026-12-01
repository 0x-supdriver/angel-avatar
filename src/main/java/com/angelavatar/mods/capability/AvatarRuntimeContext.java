package com.angelavatar.mods.capability;

import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 能力执行上下文抽象。
 *
 * <p>封装当前假人实例与服务端 {@code gameTime}，使核心调度逻辑可脱离 Minecraft 服务端独立单元测试。
 */
public interface AvatarRuntimeContext {

    String playerId();

    long gameTime();

    /** 真实运行时返回对应假人实体；纯框架单元测试中可返回 {@code null}。 */
    AngelFakePlayer fakePlayer();

    CapabilitySet capabilitySet();
}
