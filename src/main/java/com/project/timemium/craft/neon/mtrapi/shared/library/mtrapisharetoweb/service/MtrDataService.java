package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ArrivalInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlatformInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ScheduleRow;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr.MtrProvider;
import net.minecraft.server.MinecraftServer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * MTR 数据业务层：负责线网快照的缓存、跨维度合并，以及把原始班次补全成到站信息。
 * 具体数据来源由 {@link MtrProvider} 决定（3.x 或 4.x），这里不感知版本差异。
 */
public class MtrDataService {

    private final ServerThreadExecutor executor;
    private final MtrProvider provider;
    private final int cacheMillis;
    private final Object lock = new Object();

    private volatile NetworkSnapshot cached;
    private volatile long cachedAt;

    public MtrDataService(ServerThreadExecutor executor, MtrProvider provider, int cacheMillis) {
        this.executor = executor;
        this.provider = provider;
        this.cacheMillis = Math.max(0, cacheMillis);
    }

    public MtrProvider provider() {
        return provider;
    }

    public boolean available() {
        return provider.available();
    }

    public String serverVersion() {
        return executor.run(MinecraftServer::getVersion);
    }

    /** 带 TTL 的线网快照；多维度在 provider 内部已合并。 */
    public NetworkSnapshot snapshot() {
        final long now = System.currentTimeMillis();
        final NetworkSnapshot current = cached;
        if (current != null && now - cachedAt < cacheMillis) {
            return current;
        }
        return refresh();
    }

    public NetworkSnapshot refresh() {
        synchronized (lock) {
            final long now = System.currentTimeMillis();
            if (cached != null && now - cachedAt < 100L) {
                // 并发请求只真正构建一次
                return cached;
            }
            NetworkSnapshot snapshot;
            try {
                snapshot = executor.run(server -> provider.snapshot());
            } catch (RuntimeException exception) {
                MTRApiSharetoweb.LOGGER.warn("构建线网快照失败: {}", exception.getMessage());
                snapshot = cached != null ? cached : new NetworkSnapshot();
            }
            if (snapshot.generatedAt == 0) {
                // MTR 不可用时 provider 会返回空快照，这里补上生成时间让前端能区分「刚拉的」与「没数据」
                snapshot.reindex();
            }
            cached = snapshot;
            cachedAt = System.currentTimeMillis();
            return snapshot;
        }
    }

    /**
     * 读取指定车站的到站信息。
     *
     * @param station         车站
     * @param limit           最多返回多少班
     * @param includeDeparted 是否包含刚过站的班次（默认过滤掉 30 秒之前的）
     */
    public List<ArrivalInfo> arrivals(StationInfo station, int limit, boolean includeDeparted) {
        if (station == null) {
            return Collections.emptyList();
        }
        final NetworkSnapshot snapshot = snapshot();
        final List<ScheduleRow> rows = executor.run(server -> provider.schedules(station.dimension, station.id));

        final long now = System.currentTimeMillis();
        final List<ArrivalInfo> result = new ArrayList<>();
        for (ScheduleRow row : rows) {
            if (!includeDeparted && row.arrivalMillis < now - 30_000L) {
                continue;
            }
            result.add(toArrival(snapshot, station, row, now));
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    /**
     * 实时读取所有正在乘车的玩家（UUID → 乘车状态）。
     * <p>
     * <b>刻意不走缓存</b>：上车/下车、所在线路、本站与下一站、发车时间都是随时变化的瞬时状态，
     * 一旦套用 {@code snapshotCacheMillis} 前端看到的就会是过期车厢。每次调用都会切到服务端
     * 主线程现读 MTR 的内存对象。
     */
    public Map<String, RideInfo> rides() {
        if (!provider.available()) {
            return Collections.emptyMap();
        }
        try {
            return executor.run(server -> provider.rides());
        } catch (RuntimeException exception) {
            MTRApiSharetoweb.LOGGER.warn("读取玩家乘车状态失败: {}", exception.getMessage());
            return Collections.emptyMap();
        }
    }

    private ArrivalInfo toArrival(NetworkSnapshot snapshot, StationInfo station, ScheduleRow row, long now) {
        final ArrivalInfo info = new ArrivalInfo();
        info.stationId = station.id;
        info.stationName = station.name;
        info.platformId = row.platformId;
        final PlatformInfo platform = snapshot.platformIndex.get(row.platformId);
        info.platformName = platform == null ? "" : platform.name;
        info.dimension = station.dimension;
        info.transportMode = station.transportMode;

        final RouteInfo route = snapshot.routeIndex.get(row.routeId);
        if (route != null) {
            info.routeId = route.id;
            info.routeName = route.name;
            info.routeColorHex = route.colorHex;
            info.transportMode = route.transportMode;
            info.destination = row.destination == null || row.destination.isEmpty()
                    ? destination(route, row.currentStationIndex)
                    : row.destination;
        } else {
            info.routeId = row.routeId;
            info.destination = row.destination == null ? "" : row.destination;
        }

        info.arrivalTime = row.arrivalMillis;
        info.arrivalTimeIso = Instant.ofEpochMilli(row.arrivalMillis).toString();
        info.secondsUntil = Math.max(0, (row.arrivalMillis - now) / 1000L);
        info.minutesUntil = Math.round(info.secondsUntil / 6.0) / 10.0;
        info.trainCars = row.trainCars;
        info.currentStationIndex = row.currentStationIndex;
        info.realtime = row.realtime;
        return info;
    }

    /** 目的地：优先使用 MTR 在该站设置的自定义目的地，否则退回线路终点站。 */
    private String destination(RouteInfo route, int index) {
        if (route.stations.isEmpty()) {
            return "";
        }
        final int start = Math.min(route.stations.size() - 1, Math.max(0, index));
        for (int i = start; i >= 0; i--) {
            final String custom = route.stations.get(i).customDestination;
            if (custom != null && !custom.isEmpty()) {
                return custom;
            }
        }
        return route.stations.get(route.stations.size() - 1).stationName;
    }
}
