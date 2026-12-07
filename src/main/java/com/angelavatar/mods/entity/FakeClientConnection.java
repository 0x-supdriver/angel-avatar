package com.angelavatar.mods.entity;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;

/**
 * 假人专用的空连接：除拦截服务端下发给假人自身的击退/速度包外，其余出站包均丢弃，避免访问真实网络通道。
 * 移植自 Carpet {@code carpet.patches.FakeClientConnection}（MIT，Copyright (c) 2020 gnembon）。
 */
public class FakeClientConnection extends Connection {

    private final EmbeddedChannel embeddedChannel = new EmbeddedChannel();
    private AngelFakePlayer owner;

    public FakeClientConnection(PacketFlow receiving) {
        super(receiving);
        // 注册全部服务端已声明的 NeoForge 自定义负载通道与 NEOFORGE 连接类型，
        // 避免 Moonlight Lib 等模组在 OnDatapackSyncEvent / PlayerLoggedInEvent 中向假人下发自定义包时
        // 触发 NetworkRegistry.checkPacket() 的 UnsupportedOperationException 导致假人上线中断。
        try {
            net.neoforged.neoforge.network.registration.NetworkRegistry.configureMockConnection(this);
        } catch (Throwable ignored) {
            // 离线单元测试环境未初始化 NeoForge 网络注册表时安全跳过
        }
    }

    public void bindOwner(AngelFakePlayer owner) {
        this.owner = owner;
    }

    @Override
    public Channel channel() {
        // NeoForge 在登录流程中会读取 channel 属性，必须提供一个非空通道。
        return this.embeddedChannel;
    }

    @Override
    public boolean isConnected() {
        // 父类 Connection.channel 始终为 null；若不重写会导致 ServerGamePacketListenerImpl.isAcceptingMessages() 恒为 false，
        // 进而阻断原版末影珍珠传送（ThrownEnderpearl.onHit）及依赖连接状态的原版/模组逻辑。
        return this.embeddedChannel.isOpen();
    }

    @Override
    public boolean isConnecting() {
        return false;
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        if (this.embeddedChannel.isOpen()) {
            this.embeddedChannel.close();
        }
    }

    @Override
    public void flushChannel() {
        // 假人无真实网络通道，覆盖 flushChannel 避免 isConnected()==true 时父类访问 null channel.eventLoop() 抛出 NPE。
    }

    @Override
    public void setReadOnly() {
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        if (this.owner == null) {
            return;
        }
        // 原版 Player 攻击 ServerPlayer 时会发 ClientboundSetEntityMotionPacket 并立刻清零服务端 deltaMovement，
        // 这里截获该包交回假人主线程执行物理击退与重力模拟。
        if (packet instanceof ClientboundSetEntityMotionPacket motionPacket
                && motionPacket.id() == this.owner.getId()) {
            this.owner.queueExternalMotion(motionPacket.movement());
        } else if (packet instanceof ClientboundChunkBatchFinishedPacket
                && this.owner.connection != null) {
            // 假人不会回传 ServerboundChunkBatchReceivedPacket；主动确认区块批次避免 PlayerChunkSender 卡死在第一批导致 ChunkMap.isChunkTracked 恒为 false。
            this.owner.connection.chunkSender.onChunkBatchReceivedByClient(64.0F);
        }
    }

    @Override
    public void handleDisconnection() {
    }

    @Override
    public void setListenerForServerboundHandshake(PacketListener packetListener) {
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocolInfo, T packetListener) {
    }
}
