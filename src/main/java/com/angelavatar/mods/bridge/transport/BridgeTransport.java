package com.angelavatar.mods.bridge.transport;

import java.util.concurrent.CompletableFuture;

public interface BridgeTransport {
    CompletableFuture<Void> send(String text);
    void close();
    int MAX_BYTES = 256 * 1024;
}
