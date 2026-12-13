package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb;

import com.mojang.brigadier.CommandDispatcher;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.config.ApiConfig;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr.MtrProvider;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr.MtrProviders;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.BundleService;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.MtrDataService;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.PlayerService;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.ServerThreadExecutor;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web.ApiRouter;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web.WebServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 主入口：把 MTR 的线路、车站与换乘、到站信息和服务器玩家列表，
 * 以统一的 HTTP JSON 接口暴露在默认端口 25566 上。
 * <p>
 * 生命周期：服务器启动完成 → 探测 MTR 版本（3.x / 4.x）→ 启动 Web 容器 → 注册 {@code /mtrapi} 命令；
 * 服务器关闭 → 停容器。端口与鉴权等全部来自 {@code config/mtrapisharetoweb.json}。
 */
public class MTRApiSharetoweb implements ModInitializer {

    public static final String MOD_ID = "mtrapisharetoweb";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static ApiConfig config = new ApiConfig();
    private static WebServer webServer;
    private static MtrDataService dataService;
    private static PlayerService playerService;
    private static BundleService bundleService;

    @Override
    public void onInitialize() {
        config = ApiConfig.load();

        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));

        LOGGER.info("MTRApiSharetoweb 已加载（默认端口 {}，配置见 {}）", config.port, ApiConfig.path());
    }

    private void onServerStarted(MinecraftServer server) {
        if (!config.enabled) {
            LOGGER.info("配置中 enabled=false，本次不启动 HTTP 接口");
            return;
        }
        try {
            startWeb(server);
        } catch (Exception exception) {
            LOGGER.error("启动 HTTP 接口失败: {}", exception.getMessage(), exception);
        }
    }

    private void onServerStopping(MinecraftServer server) {
        stopWeb();
        dataService = null;
        playerService = null;
    }

    /** 启动（或重启）Web 容器。 */
    private static synchronized void startWeb(MinecraftServer server) throws Exception {
        stopWeb();

        final ServerThreadExecutor executor = new ServerThreadExecutor(server, config.requestTimeoutMillis);
        final MtrProvider provider = MtrProviders.create(server);
        dataService = new MtrDataService(executor, provider, config.snapshotCacheMillis);
        playerService = new PlayerService(executor, dataService, config.includePlayerCoordinates);

        // 聚合帧：/api/v1/all 的整份 JSON 由它每 refreshIntervalMillis 重建并预序列化
        bundleService = new BundleService(executor, dataService, playerService, config);
        bundleService.start();

        final ApiRouter router = new ApiRouter(config, dataService, playerService, bundleService);
        webServer = WebServer.create(config.bindAddress, config.port, config.threadPoolSize, router);
        webServer.start();

        LOGGER.info("HTTP 接口已启动: {}（数据来源: {}，MTR 可用: {}）",
                config.baseUrl(), provider.name(), provider.available());
        if (!provider.available()) {
            LOGGER.warn("MTR 数据当前不可用，接口会返回空数据。原因: {}（可用 /api/v1/debug 查看详情）",
                    provider.unavailableReason());
        }
    }

    private static synchronized void stopWeb() {
        if (bundleService != null) {
            bundleService.stop();
            bundleService = null;
        }
        if (webServer != null) {
            webServer.stop();
            webServer = null;
            LOGGER.info("HTTP 接口已停止");
        }
    }

    private void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("mtrapi")
                .requires(source -> source.hasPermissionLevel(2))
                .then(CommandManager.literal("status").executes(context -> {
                    final ServerCommandSource source = context.getSource();
                    source.sendFeedback(() -> Text.literal(statusLine()), false);
                    return 1;
                }))
                .then(CommandManager.literal("reload").executes(context -> {
                    final ServerCommandSource source = context.getSource();
                    config = ApiConfig.load();
                    if (!config.enabled) {
                        stopWeb();
                        source.sendFeedback(() -> Text.literal("配置已重载，enabled=false，HTTP 接口已停止"), true);
                        return 1;
                    }
                    try {
                        startWeb(source.getServer());
                        source.sendFeedback(() -> Text.literal("配置已重载，监听 " + config.baseUrl()), true);
                    } catch (Exception exception) {
                        LOGGER.error("重载失败: {}", exception.getMessage(), exception);
                        source.sendError(Text.literal("重载失败: " + exception.getMessage()));
                    }
                    return 1;
                })));
    }

    /** /mtrapi status 的一行摘要。 */
    private static String statusLine() {
        if (webServer == null) {
            return "MTRApiSharetoweb: HTTP 接口未运行（端口 " + config.port + "）";
        }
        if (dataService == null) {
            return "MTRApiSharetoweb: 已监听 " + config.baseUrl() + "，数据层尚未初始化";
        }
        final NetworkSnapshot snapshot = dataService.snapshot();
        return String.format("MTRApiSharetoweb: %s | %s | 线路 %d / 车站 %d / 站台 %d | 聚合帧 %dms（每 %dms 一帧）",
                config.baseUrl(), dataService.provider().name(),
                snapshot.routes.size(), snapshot.stations.size(), snapshot.platforms.size(),
                bundleService == null ? 0 : bundleService.lastBuildMillis(),
                config.refreshIntervalMillis);
    }

    public static ApiConfig config() {
        return config;
    }

    public static WebServer webServer() {
        return webServer;
    }

    public static MtrDataService dataService() {
        return dataService;
    }

    /** 读取指定 mod 的版本号，未安装返回空串。 */
    public static String modVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("");
    }

    public static String modVersion() {
        return modVersion(MOD_ID);
    }
}
