package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.pairing.PairingIdentity;
import com.github.serezhka.airplay.server.AirPlayConfig;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.handler.control.ControlHandler;
import com.github.serezhka.airplay.server.internal.handler.control.HlsFcupService;
import com.github.serezhka.airplay.server.internal.handler.session.SessionManager;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.rtsp.RtspDecoder;
import io.netty.handler.codec.rtsp.RtspEncoder;
import io.netty.handler.logging.ByteBufFormat;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;

@Slf4j
public class ControlServer implements Runnable {

    private final SessionManager sessionManager;
    private final HlsFcupService hlsFcupService;

    private final AirPlayConfig airPlayConfig;
    private final Playback airPlayConsumer;

    private Thread thread;
    private volatile java.util.concurrent.CountDownLatch started;

    @Getter
    private int port;

    public ControlServer(AirPlayConfig airPlayConfig, Playback airPlayConsumer, PairingIdentity identity) {
        this.sessionManager = new SessionManager(identity);
        this.airPlayConfig = airPlayConfig;
        this.airPlayConsumer = airPlayConsumer;
        this.hlsFcupService = new HlsFcupService(sessionManager, airPlayConsumer);
        airPlayConsumer.setObserver(new Playback.Observer() {
            @Override
            public void onEnded() {
                hlsFcupService.refreshActivePlaylists();
            }

            @Override
            public void onPresented() {
                hlsFcupService.onPlaybackPresented();
            }

            @Override
            public void onSeekDisplayed() {
                hlsFcupService.onSeekDisplayed();
            }
        });
    }

    public void start() throws InterruptedException {
        started = new java.util.concurrent.CountDownLatch(1);
        thread = new Thread(this, "airplay-control");
        thread.start();
        // Latch instead of wait/notify: the bind can finish before wait() is reached.
        if (!started.await(15, java.util.concurrent.TimeUnit.SECONDS) || port == 0) {
            throw new IllegalStateException("AirPlay control server failed to start");
        }
    }

    public void stop() {
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    @Override
    public void run() {
        var serverBootstrap = new ServerBootstrap();
        var bossGroup = eventLoopGroup();
        var workerGroup = eventLoopGroup();
        try {
            serverBootstrap
                    .group(bossGroup, workerGroup)
                    .channel(serverSocketChannelClass())
                    .localAddress(new InetSocketAddress(0))
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        public void initChannel(final SocketChannel ch) {
                            ch.pipeline().addLast(
                                    new RtspDecoder(),
                                    new RtspEncoder(),
                                    new HttpObjectAggregator(2 * 1024 * 1024),
                                    new LoggingHandler(LogLevel.DEBUG, ByteBufFormat.SIMPLE),
                                    new ControlHandler(sessionManager, hlsFcupService, airPlayConfig, airPlayConsumer));
                        }
                    })
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.SO_REUSEADDR, true)
                    .childOption(ChannelOption.SO_KEEPALIVE, true);
            io.netty.channel.ChannelFuture channelFuture;
            try {
                // Standard AirPlay port first (firewall friendly), random port if it is taken.
                channelFuture = serverBootstrap.bind(new InetSocketAddress(7000)).sync();
            } catch (Exception busy) {
                channelFuture = serverBootstrap.bind(new InetSocketAddress(0)).sync();
            }

            log.info("AirPlay control server listening on port: {}",
                    port = ((InetSocketAddress) channelFuture.channel().localAddress()).getPort());

            started.countDown();

            channelFuture.channel().closeFuture().sync();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("AirPlay control server failed", e);
        } finally {
            if (started != null) started.countDown();
            log.info("AirPlay control server stopped");
            bossGroup.shutdownGracefully();
            workerGroup.shutdownGracefully();
        }
    }

    private EventLoopGroup eventLoopGroup() {
        return NettyEventLoops.create();
    }

    private Class<? extends ServerSocketChannel> serverSocketChannelClass() {
        return NioServerSocketChannel.class;
    }
}
