package com.angelavatar.mods.bridge.transport;

import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import java.util.concurrent.CompletableFuture;

public record ServerTransport(Channel channel) implements BridgeTransport {
    @Override public CompletableFuture<Void> send(String text) {
        var result = new CompletableFuture<Void>();
        channel.writeAndFlush(new TextWebSocketFrame(text)).addListener(f -> {
            if (f.isSuccess()) result.complete(null);
            else result.completeExceptionally(f.cause());
        });
        return result;
    }
    @Override public void close() { channel.close(); }
}
