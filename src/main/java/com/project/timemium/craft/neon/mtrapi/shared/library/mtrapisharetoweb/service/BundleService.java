package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.config.ApiConfig;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ArrivalInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlayerInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web.BundlePayload;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 聚合帧：把线路、车站（含换乘）、到站、玩家与实时乘车状态合并成一份 JSON，
 * 由后台线程按 {@code refreshIntervalMillis}（默认 2000ms）周期重建。
 * <p>
 * 设计要点：
 * <ul>
 *   <li><b>预序列化</b>：每帧在后台线程直接序列化成 {@code byte[]}，请求进来只是把字节写出去，
 *       不解析、不组装、不碰主线程。多个客户端同时轮询时成本几乎为零。</li>
 *   <li><b>同一时刻</b>：整帧的读取在一次主线程任务里完成，线路/车站/到站/玩家来自同一 tick，
 *       不会出现「线路已经变了、到站还是上一秒」的撕裂。</li>
 *   <li><b>失败保留上一帧</b>：重建异常时不清空，继续供应上一帧（{@code ageMillis} 会变大），
 *       避免偶发异常让所有客户端瞬间拿不到数据。</li>
 * </ul>
 */
public class BundleService {

    private final ServerThreadExecutor executor;
    private final MtrDataService data;
    private final PlayerService players;
    private final ApiConfig config;

    private final int intervalMillis;
    private final boolean includeArrivals;
    private final int arrivalsPerStation;
    private final int maxStationsWithArrivals;

    private final ScheduledExecutorService scheduler;
    /** 保证同一时刻只有一次重建，避免定时线程与强制刷新互相穿插。 */
    private final Object buildLock = new Object();

    private volatile byte[] body;
    private volatile long generatedAt;
    private volatile long lastBuildMillis;
    private volatile long buildCount;
    private volatile long failureCount;
    private volatile String lastError = "";
    private volatile boolean running;
    private volatile String minecraftVersion;

    public BundleService(ServerThreadExecutor executor, MtrDataService data, PlayerService players, ApiConfig config) {
        this.executor = executor;
        this.data = data;
        this.players = players;
        this.config = config;
        this.intervalMillis = Math.max(200, config.refreshIntervalMillis);
        this.includeArrivals = config.includeArrivalsInBundle;
        this.arrivalsPerStation = Math.max(1, config.bundleArrivalsPerStation);
        this.maxStationsWithArrivals = config.bundleMaxStationsWithArrivals;

        final ThreadFactory factory = runnable -> {
            final Thread thread = new Thread(runnable, "mtrapisharetoweb-bundle");
            thread.setDaemon(true);
            return thread;
        };
        this.scheduler = Executors.newSingleThreadScheduledExecutor(factory);
    }

    /** 启动：先同步构建一帧，保证第一个请求就有数据，再开始周期刷新。 */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        rebuild();
        scheduler.scheduleWithFixedDelay(this::tick, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
        MTRApiSharetoweb.LOGGER.info("聚合帧已启动：每 {}ms 重建一次（到站 {}，每站 {} 班，最多 {} 站）",
                intervalMillis, includeArrivals ? "开启" : "关闭", arrivalsPerStation,
                maxStationsWithArrivals == 0 ? "不限" : String.valueOf(maxStationsWithArrivals));
    }

    public synchronized void stop() {
        running = false;
        scheduler.shutdownNow();
        body = null;
        generatedAt = 0;
    }

    private void tick() {
        if (!running) {
            return;
        }
        try {
            rebuild();
        } catch (Throwable throwable) {
            // 定时任务一旦抛出异常就会被静默终止，这里必须兜住
            MTRApiSharetoweb.LOGGER.warn("聚合帧重建失败: {}", throwable.getMessage());
        }
    }

    /** 重建一帧。并发调用只会有一个真正执行，其余等待后直接复用结果。 */
    public void rebuild() {
        synchronized (buildLock) {
            final long begin = System.nanoTime();
            try {
                final Map<String, Object> payload = executor.run(server -> collect());
                final long generated = System.currentTimeMillis();
                final String json = "{\"ok\":true,\"serverTime\":" + generated + ",\"data\":"
                        + Json.GSON.toJson(payload) + "}";
                body = json.getBytes(StandardCharsets.UTF_8);
                generatedAt = generated;
                lastError = "";
            } catch (Throwable throwable) {
                failureCount++;
                lastError = throwable.getClass().getSimpleName() + ": " + throwable.getMessage();
                MTRApiSharetoweb.LOGGER.warn("聚合帧重建失败（保留上一帧）: {}", lastError);
            } finally {
                lastBuildMillis = (System.nanoTime() - begin) / 1_000_000L;
                buildCount++;
            }
        }
    }

    /** 当前帧的完整响应体（{@code {ok, serverTime, data}}），未生成过则先同步构建一次。 */
    public byte[] payload() {
        byte[] current = body;
        if (current == null) {
            rebuild();
            current = body;
        }
        return current;
    }

    public long generatedAt() {
        return generatedAt;
    }

    public long ageMillis() {
        return generatedAt == 0 ? -1 : Math.max(0, System.currentTimeMillis() - generatedAt);
    }

    public int intervalMillis() {
        return intervalMillis;
    }

    public long buildCount() {
        return buildCount;
    }

    public long failureCount() {
        return failureCount;
    }

    public long lastBuildMillis() {
        return lastBuildMillis;
    }

    public String lastError() {
        return lastError;
    }

    public boolean running() {
        return running;
    }

    // ------------------------------------------------------------------ 帧内容

    /** 在服务器主线程执行：所有数据在同一 tick 读取，保证帧内一致。 */
    private Map<String, Object> collect() {
        final NetworkSnapshot snapshot = data.snapshot();
        final List<PlayerInfo> playerList = players.list(true);
        if (minecraftVersion == null) {
            minecraftVersion = data.serverVersion();
        }

        final List<RouteInfo> routes = visibleRoutes(snapshot);
        final Map<String, List<ArrivalInfo>> arrivals = collectArrivals(snapshot);
        return BundlePayload.build(snapshot, routes, playerList, arrivals, status(), intervalMillis);
    }

    /** 隐藏线路是否输出与其他接口保持一致，避免同一份数据在不同端点表现不一致。 */
    private List<RouteInfo> visibleRoutes(NetworkSnapshot snapshot) {
        if (config.includeHiddenRoutes) {
            return snapshot.routes;
        }
        final List<RouteInfo> routes = new ArrayList<>(snapshot.routes.size());
        for (RouteInfo route : snapshot.routes) {
            if (!route.hidden) {
                routes.add(route);
            }
        }
        return routes;
    }

    /**
     * 全站到站。站点很多时按「经过线路多的优先」截断，避免每 2 秒在主线程上算上千次。
     * 未进入 {@code arrivals} 的车站依然完整出现在 {@code stations} 里。
     */
    private Map<String, List<ArrivalInfo>> collectArrivals(NetworkSnapshot snapshot) {
        if (!includeArrivals || !data.available()) {
            return Collections.emptyMap();
        }
        List<StationInfo> targets = new ArrayList<>(snapshot.stations);
        if (maxStationsWithArrivals > 0 && targets.size() > maxStationsWithArrivals) {
            targets.sort(Comparator
                    .comparingInt((StationInfo station) -> station.routes.size()).reversed()
                    .thenComparingLong(station -> station.id));
            targets = new ArrayList<>(targets.subList(0, maxStationsWithArrivals));
        }

        final Map<String, List<ArrivalInfo>> result = new LinkedHashMap<>();
        for (StationInfo station : targets) {
            final List<ArrivalInfo> rows = data.arrivals(station, arrivalsPerStation, false);
            if (!rows.isEmpty()) {
                result.put(String.valueOf(station.id), rows);
            }
        }
        return result;
    }

    private Map<String, Object> status() {
        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("modVersion", MTRApiSharetoweb.modVersion());
        status.put("mtrVersion", MTRApiSharetoweb.modVersion("mtr"));
        status.put("provider", data.provider().name());
        status.put("mtrAvailable", data.available());
        status.put("minecraftVersion", minecraftVersion == null ? "" : minecraftVersion);
        status.put("maxPlayers", players.maxPlayers());
        return status;
    }
}
