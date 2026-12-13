package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次线网快照：某几个维度合并后的线路、车站、站台。
 * <p>
 * {@code routes} / {@code stations} / {@code platforms} 会被 JSON 序列化，
 * 索引字段标记为 transient，仅用于服务端查询。
 */
public class NetworkSnapshot {
    public List<RouteInfo> routes = new ArrayList<>();
    public List<StationInfo> stations = new ArrayList<>();
    public List<PlatformInfo> platforms = new ArrayList<>();
    public List<String> dimensions = new ArrayList<>();
    public long generatedAt;

    public transient Map<Long, RouteInfo> routeIndex = new LinkedHashMap<>();
    public transient Map<Long, StationInfo> stationIndex = new LinkedHashMap<>();
    public transient Map<Long, PlatformInfo> platformIndex = new LinkedHashMap<>();

    /**
     * 合并另一个维度的快照。MTR 的实体 ID 全局唯一，跨维度不会重复，
     * 所以这里直接拼接后重建索引即可。
     */
    public NetworkSnapshot merge(NetworkSnapshot other) {
        if (other == null) {
            return this;
        }
        for (RouteInfo route : other.routes) {
            routes.add(route);
        }
        for (StationInfo station : other.stations) {
            stations.add(station);
        }
        for (PlatformInfo platform : other.platforms) {
            platforms.add(platform);
        }
        for (String dimension : other.dimensions) {
            if (!dimensions.contains(dimension)) {
                dimensions.add(dimension);
            }
        }
        reindex();
        return this;
    }

    public void reindex() {
        routeIndex.clear();
        stationIndex.clear();
        platformIndex.clear();
        routes.sort(Comparator.comparing((RouteInfo r) -> nullToEmpty(r.name), String.CASE_INSENSITIVE_ORDER).thenComparingLong(r -> r.id));
        stations.sort(Comparator.comparing((StationInfo s) -> nullToEmpty(s.name), String.CASE_INSENSITIVE_ORDER).thenComparingLong(s -> s.id));
        platforms.sort(Comparator.comparingLong(p -> p.id));
        for (RouteInfo route : routes) {
            routeIndex.put(route.id, route);
        }
        for (StationInfo station : stations) {
            stationIndex.put(station.id, station);
        }
        for (PlatformInfo platform : platforms) {
            platformIndex.put(platform.id, platform);
        }
        generatedAt = System.currentTimeMillis();
    }

    public boolean isEmpty() {
        return routes.isEmpty() && stations.isEmpty();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
