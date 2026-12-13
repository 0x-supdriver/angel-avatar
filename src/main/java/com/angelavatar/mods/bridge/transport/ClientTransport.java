package com.angelavatar.mods.bridge.transport;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import com.angelavatar.mods.bridge.session.BridgeSession;

public final class ClientTransport implements BridgeTransport, WebSocket.Listener {
    private final BridgeSession owner;
    private final StringBuilder buffer = new StringBuilder();
    private volatile WebSocket socket;
    private volatile boolean closed;

    public ClientTransport(BridgeSession owner) { this.owner = owner; }

    public void connect(HttpClient client, URI uri) {
        client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, this)
                .whenComplete((ws, error) -> { if (error != null) owner.lost(this); });
    }

    @Override public void onOpen(WebSocket ws) {
        socket = ws;
        if (closed) { ws.abort(); return; }
        owner.opened(this);
        ws.request(1);
    }

    @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        if (buffer.length() + data.length() > MAX_BYTES) {
            owner.lost(this);
            return null;
        }
        buffer.append(data);
        if (last) {
            String raw = buffer.toString();
            buffer.setLength(0);
            owner.receive(this, raw);
        }
        ws.request(1);
        return null;
    }

    @Override public void onError(WebSocket ws, Throwable error) { owner.lost(this); }
    @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        owner.lost(this);
        return null;
    }
    @Override public CompletableFuture<Void> send(String text) {
        return socket.sendText(text, true).thenApply(ignored -> null);
    }
    @Override public void close() {
        closed = true;
        if (socket != null) socket.abort();
    }
}
