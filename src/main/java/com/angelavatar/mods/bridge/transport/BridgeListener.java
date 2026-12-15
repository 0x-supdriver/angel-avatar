package com.angelavatar.mods.bridge.transport;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.websocketx.*;
import io.netty.handler.timeout.ReadTimeoutHandler;
import com.angelavatar.mods.bridge.session.BridgeSession;
import com.angelavatar.mods.config.NetworkConfig;

/** 一个服务端一个监听器。所有绑定变更在同一事件循环串行处理。 */
public final class BridgeListener implements AutoCloseable {
    private final EventLoopGroup group = new NioEventLoopGroup(1);
    private final Function<String,BridgeSession> lookup;
    private volatile NetworkConfig active;
    private Channel channel;
    private volatile String status = "未启用";

    public BridgeListener(Function<String,BridgeSession> lookup) { this.lookup = lookup; }
    public String status() { return status; }

    public void configure(NetworkConfig next) {
        active = next;
        status = next.enabled() ? "正在绑定" : "未启用";
        group.execute(() -> {
            if (active != next) return;
            if (channel != null && channel.isActive() && next.enabled()
                    && channel.localAddress() instanceof java.net.InetSocketAddress addr
                    && addr.getPort() == next.port() && addr.getAddress().getHostAddress().equals(next.host())) {
                status = "监听中 " + next;
                return;
            }
            if (channel == null) bind(next, false);
            else channel.close().addListener(closed -> bind(next, true));
        });
    }

    private void bind(NetworkConfig next, boolean rebinding) {
        if (!next.enabled() || active != next) return;
        var bind = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .option(ChannelOption.SO_REUSEADDR, true)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast("deadline", new ReadTimeoutHandler(10))
                                .addLast(new HttpServerCodec(), new HttpObjectAggregator(8192), new Upgrade(active));
                    }
                }).bind(next.host(), next.port());
        channel = bind.channel();
        bind.addListener(f -> {
            if (active != next || channel != bind.channel()) return;
            // close 通知到达时，旧 NIO 监听端口可能仍在释放。只对当前重绑定尝试补一次。
            if (rebinding && f.cause() instanceof java.net.BindException) {
                group.schedule(() -> {
                    if (channel == bind.channel()) bind(next, false);
                }, 50, TimeUnit.MILLISECONDS);
                return;
            }
            status = f.isSuccess() ? "监听中 " + next : "绑定失败 " + next;
            if (!f.isSuccess()) com.mojang.logging.LogUtils.getLogger().warn("B2M {}", status);
        });
    }

    @Override public void close() {
        active = null;
        group.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    private final class Upgrade extends SimpleChannelInboundHandler<Object> {
        private final NetworkConfig settings;
        private BridgeSession session;
        private ServerTransport transport;

        Upgrade(NetworkConfig settings) { this.settings = settings; }

        private void reject(ChannelHandlerContext ctx, HttpResponseStatus status) {
            var reply = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status);
            reply.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, 0);
            ctx.writeAndFlush(reply).addListener(ChannelFutureListener.CLOSE);
        }

        @Override protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
            if (settings == null || !settings.enabled() || settings != active) { ctx.close(); return; }
            if (msg instanceof FullHttpRequest request && transport == null) {
                String auth = request.headers().get(HttpHeaderNames.AUTHORIZATION, "");
                if (!MessageDigest.isEqual(("Bearer " + settings.serverToken()).getBytes(StandardCharsets.UTF_8),
                        auth.getBytes(StandardCharsets.UTF_8))) {
                    reject(ctx, HttpResponseStatus.UNAUTHORIZED);
                    return;
                }
                if (!request.uri().matches("/avatar/[A-Za-z0-9_]{1,16}")) {
                    reject(ctx, HttpResponseStatus.NOT_FOUND);
                    return;
                }
                var handshaker = new WebSocketServerHandshakerFactory("ws://localhost" + request.uri(),
                        null, false, BridgeTransport.MAX_BYTES).newHandshaker(request);
                if (handshaker == null || !HttpMethod.GET.equals(request.method())
                        || !request.headers().containsValue(HttpHeaderNames.UPGRADE, "websocket", true)
                        || !request.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_KEY)) {
                    reject(ctx, HttpResponseStatus.BAD_REQUEST);
                    return;
                }
                session = lookup.apply(request.uri().substring("/avatar/".length()));
                if (session == null || !session.model.connectionMode().inbound()) {
                    reject(ctx, HttpResponseStatus.NOT_FOUND);
                    return;
                }
                var candidate = new ServerTransport(ctx.channel());
                if (!session.reserve(candidate)) {
                    reject(ctx, HttpResponseStatus.CONFLICT);
                    return;
                }
                transport = candidate;
                ctx.pipeline().addBefore(ctx.name(), "frames", new WebSocketFrameAggregator(BridgeTransport.MAX_BYTES));
                var responseHeaders = new DefaultHttpHeaders();
                responseHeaders.set("X-Avatar-Player-Id", session.playerId());
                responseHeaders.set("X-Avatar-Display-Name",
                        URLEncoder.encode(session.displayName(), StandardCharsets.UTF_8).replace("+", "%20"));
                handshaker.handshake(ctx.channel(), request, responseHeaders, ctx.newPromise()).addListener(f -> {
                    if (!f.isSuccess() || settings != active) { ctx.close(); return; }
                    ctx.pipeline().remove("deadline");
                    session.opened(transport);
                });
            } else if (msg instanceof TextWebSocketFrame text && transport != null) {
                session.receive(transport, text.text());
            } else if (msg instanceof PingWebSocketFrame ping) {
                ctx.writeAndFlush(new PongWebSocketFrame(ping.content().retain()));
            } else if (msg instanceof CloseWebSocketFrame close) {
                ctx.writeAndFlush(close.retain()).addListener(ChannelFutureListener.CLOSE);
            } else if (!(msg instanceof PongWebSocketFrame)) ctx.close();
        }

        @Override public void channelInactive(ChannelHandlerContext ctx) {
            if (transport != null) session.lost(transport);
            ctx.fireChannelInactive();
        }
        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) { ctx.close(); }
    }
}
