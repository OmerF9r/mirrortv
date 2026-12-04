package com.github.serezhka.airplay.server.internal;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;

/** Netty 4.2 event-loop factory. Android build: NIO only (no native epoll transport). */
final class NettyEventLoops {

    private NettyEventLoops() {
    }

    static EventLoopGroup create() {
        return new MultiThreadIoEventLoopGroup(NioIoHandler.newFactory());
    }
}
