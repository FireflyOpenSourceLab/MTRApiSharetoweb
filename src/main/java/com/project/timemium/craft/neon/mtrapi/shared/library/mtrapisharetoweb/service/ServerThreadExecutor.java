package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr.MtrReflect;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web.ApiException;
import net.minecraft.server.MinecraftServer;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Minecraft 的数据结构（MTR 的 RailwayData、玩家列表）都不是线程安全的，
 * 只能在服务端主线程访问。HTTP 请求跑在独立线程池里，所以统一通过这里切回主线程，
 * 并带超时保护，避免一个卡住的请求把 Tomcat 式的线程池拖死。
 */
public class ServerThreadExecutor {

    private final MinecraftServer server;
    private final int timeoutMillis;

    public ServerThreadExecutor(MinecraftServer server, int timeoutMillis) {
        this.server = server;
        this.timeoutMillis = timeoutMillis;
    }

    public MinecraftServer server() {
        return server;
    }

    public <T> T run(Function<MinecraftServer, T> task) {
        if (!server.isRunning()) {
            throw ApiException.unavailable("服务器尚未启动或正在关闭");
        }
        if (server.isOnThread()) {
            return task.apply(server);
        }

        final CompletableFuture<T> future = new CompletableFuture<>();
        server.execute(() -> {
            try {
                future.complete(task.apply(server));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });

        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new ApiException(504, "server_thread_timeout", "等待服务器主线程超时（" + timeoutMillis + "ms）");
        } catch (ExecutionException exception) {
            throw new ApiException(500, "server_thread_error", MtrReflect.rootMessage(exception));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "interrupted", "请求被中断");
        }
    }
}
