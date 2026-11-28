package com.angelavatar.mods.entity;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/**
 * 假人专用的空连接：所有出站包被丢弃，避免访问真实网络通道。
 * 移植自 Carpet {@code carpet.patches.FakeClientConnection}（MIT，Copyright (c) 2020 gnembon）。
 */
public class FakeClientConnection extends Connection {

    private final EmbeddedChannel embeddedChannel = new EmbeddedChannel();

    public FakeClientConnection(PacketFlow receiving) {
        super(receiving);
    }

    @Override
    public Channel channel() {
        // NeoForge 在登录流程中会读取 channel 属性，必须提供一个非空通道。
        return this.embeddedChannel;
    }

    @Override
    public void setReadOnly() {
    }

    @Override
    public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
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
