package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 基于 JDK 内置 HttpServer 的轻量 Web 容器。
 * 不引入额外依赖（不需要 Netty/Spark），对服务端 jar 体积与类加载都很友好。
 */
public class WebServer {

    private final HttpServer server;
    private final ExecutorService executor;
    private final String bindAddress;
    private final int port;

    public static WebServer create(String bindAddress, int port, int threads, ApiRouter router) throws IOException {
        final InetSocketAddress address = new InetSocketAddress(bindAddress, port);
        if (address.isUnresolved()) {
            throw new IOException("无法解析监听地址: " + bindAddress);
        }
        final HttpServer httpServer;
        try {
            httpServer = HttpServer.create(address, 64);
        } catch (BindException exception) {
            throw new IOException("端口 " + port + " 已被占用（" + bindAddress + "）", exception);
        }
        final ThreadFactory factory = runnable -> {
            final Thread thread = new Thread(runnable, "mtrapisharetoweb-http");
            thread.setDaemon(true);
            return thread;
        };
        final ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads), factory);
        httpServer.setExecutor(pool);
        httpServer.createContext("/", router);
        return new WebServer(httpServer, pool, bindAddress, port);
    }

    private WebServer(HttpServer server, ExecutorService executor, String bindAddress, int port) {
        this.server = server;
        this.executor = executor;
        this.bindAddress = bindAddress;
        this.port = port;
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(1);
        executor.shutdownNow();
    }

    public String bindAddress() {
        return bindAddress;
    }

    public int port() {
        return port;
    }
}
