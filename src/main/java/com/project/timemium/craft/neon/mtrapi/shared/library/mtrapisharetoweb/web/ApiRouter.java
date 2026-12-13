package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.config.ApiConfig;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ArrivalInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlayerInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ServerStatus;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.BundleService;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.MtrDataService;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service.PlayerService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 路由分发。所有响应都是 {@code {ok, serverTime, data}} 或 {@code {ok:false, error:{code,message}}}，
 * 这样前端只需要处理一种结构。
 */
public class ApiRouter implements HttpHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger("mtrapisharetoweb/ApiRouter");

    private final ApiConfig config;
    private final MtrDataService data;
    private final PlayerService players;
    private final BundleService bundle;
    private final long startedAt = System.currentTimeMillis();

    public ApiRouter(ApiConfig config, MtrDataService data, PlayerService players, BundleService bundle) {
        this.config = config;
        this.data = data;
        this.players = players;
        this.bundle = bundle;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        final long begin = System.nanoTime();
        String path = "/";
        try {
            Http.cors(exchange, config.allowCors);
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            path = normalize(exchange.getRequestURI().getPath());
            checkToken(exchange);

            final String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                throw new ApiException(405, "method_not_allowed", "该接口只支持 GET");
            }
            dispatch(exchange, path);
        } catch (ApiException exception) {
            Http.error(exchange, exception.status(), exception.code(), exception.getMessage());
        } catch (Throwable throwable) {
            LOGGER.error("处理请求 {} 时出错", path, throwable);
            try {
                Http.error(exchange, 500, "internal_error", throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
            } catch (IOException ignored) {
                // 客户端可能已经断开
            }
        } finally {
            exchange.close();
            if (config.logRequests) {
                LOGGER.info("{} {} -> {}ms", exchange.getRequestMethod(), path, (System.nanoTime() - begin) / 1_000_000L);
            }
        }
    }

    private String normalize(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        String result = path;
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private void checkToken(HttpExchange exchange) {
        if (!config.hasToken()) {
            return;
        }
        final String header = exchange.getRequestHeaders().getFirst("X-Api-Token");
        final String query = Http.query(exchange).get("token");
        if (!config.accessToken.equals(header) && !config.accessToken.equals(query)) {
            throw ApiException.unauthorized();
        }
    }

    private void dispatch(HttpExchange exchange, String path) throws IOException {
        if ("/".equals(path) || "/api".equals(path) || "/api/v1".equals(path)) {
            index(exchange);
            return;
        }
        switch (path) {
            case "/api/v1/health" -> health(exchange);
            case "/api/v1/all" -> allInOne(exchange);
            case "/api/v1/network" -> network(exchange);
            case "/api/v1/routes" -> routeList(exchange);
            case "/api/v1/stations" -> stationList(exchange);
            case "/api/v1/arrivals" -> {
                final Map<String, String> params = Http.query(exchange);
                final String station = Http.str(params, "station", "");
                if (station.isEmpty()) {
                    throw ApiException.badRequest("缺少 station 参数（可传车站 ID 或车站名）");
                }
                arrivals(exchange, findStation(data.snapshot(), station), params);
            }
            case "/api/v1/players" -> {
                final Map<String, String> params = Http.query(exchange);
                Http.ok(exchange, players.list(Http.boolParam(params, "ride", true)));
            }
            case "/api/v1/rides" -> rides(exchange);
            case "/api/v1/debug" -> debug(exchange);
            default -> {
                if (path.startsWith("/api/v1/routes/")) {
                    routeDetail(exchange, path.substring("/api/v1/routes/".length()));
                } else if (path.startsWith("/api/v1/stations/")) {
                    stationDetail(exchange, path.substring("/api/v1/stations/".length()));
                } else if (path.startsWith("/api/v1/players/")) {
                    playerDetail(exchange, path.substring("/api/v1/players/".length()));
                } else {
                    throw ApiException.notFound("未知接口: " + path);
                }
            }
        }
    }

    // ------------------------------------------------------------------ 索引

    private void index(HttpExchange exchange) throws IOException {
        final List<Map<String, Object>> endpoints = new ArrayList<>();
        endpoints.add(endpoint("GET", "/api/v1/all", "全部数据的聚合帧（线路 + 车站 + 换乘 + 站台 + 到站 + 玩家 + 乘车），后台每 2 秒重建一次；?refresh=true 立即重建"));
        endpoints.add(endpoint("GET", "/api/v1/health", "运行状态、MTR 桥接是否正常、各类数量统计"));
        endpoints.add(endpoint("GET", "/api/v1/network", "完整线网快照（线路 + 车站 + 站台），适合渲染线路图"));
        endpoints.add(endpoint("GET", "/api/v1/routes", "线路列表，支持 q / transportMode / includeHidden / limit / offset"));
        endpoints.add(endpoint("GET", "/api/v1/routes/{id}", "单条线路详情，附有序站序"));
        endpoints.add(endpoint("GET", "/api/v1/routes/{id}/stations", "单条线路的站序"));
        endpoints.add(endpoint("GET", "/api/v1/stations", "车站列表，支持 q / interchangeOnly / transportMode / limit / offset"));
        endpoints.add(endpoint("GET", "/api/v1/stations/{id}", "单个车站详情，含所属线路、是否换乘站、可换乘车站、出口"));
        endpoints.add(endpoint("GET", "/api/v1/stations/{id}/arrivals", "该站到站信息，支持 limit / includeDeparted"));
        endpoints.add(endpoint("GET", "/api/v1/arrivals?station={id|name}", "按车站 ID 或名称查询到站信息"));
        endpoints.add(endpoint("GET", "/api/v1/players", "在线玩家列表，含实时乘车状态（?ride=false 可关闭）"));
        endpoints.add(endpoint("GET", "/api/v1/players/{uuid|name}", "单个玩家详情，含所在列车、线路、本站与下一站"));
        endpoints.add(endpoint("GET", "/api/v1/players/{uuid|name}/ride", "只看该玩家的实时乘车状态"));
        endpoints.add(endpoint("GET", "/api/v1/rides", "所有正在乘车（在列车上）的玩家及其线路/本站/下一站/发车时间"));
        endpoints.add(endpoint("GET", "/api/v1/debug", "反射桥接诊断信息，接口为空时先看这里"));

        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mod", "MTRApiSharetoweb");
        payload.put("version", MTRApiSharetoweb.modVersion());
        payload.put("docs", "所有响应为 {ok, serverTime, data}；错误为 {ok:false, error:{code, message}}");
        payload.put("endpoints", endpoints);
        Http.ok(exchange, payload);
    }

    private Map<String, Object> endpoint(String method, String path, String description) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("method", method);
        entry.put("path", path);
        entry.put("description", description);
        return entry;
    }

    // ------------------------------------------------------------------ 聚合帧

    /**
     * 全部数据的一帧：线路 + 车站（含换乘）+ 站台 + 到站 + 玩家 + 实时乘车状态。
     * <p>
     * 帧由 {@link BundleService} 每 {@code refreshIntervalMillis}（默认 2000ms）在后台重建并预序列化，
     * 这里只把字节写出去，不再触发任何主线程读取。需要立刻重建一帧可加 {@code ?refresh=true}。
     */
    private void allInOne(HttpExchange exchange) throws IOException {
        final Map<String, String> params = Http.query(exchange);
        if (Http.boolParam(params, "refresh", false)) {
            bundle.rebuild();
        }
        final byte[] body = bundle.payload();
        if (body == null) {
            throw new ApiException(503, "bundle_unavailable", "聚合帧尚未生成: " + bundle.lastError());
        }
        final int maxAgeSeconds = Math.max(1, bundle.intervalMillis() / 1000);
        Http.sendBytes(exchange, body, bundle.generatedAt(), maxAgeSeconds, bundle.ageMillis());
    }

    // ------------------------------------------------------------------ 健康检查

    private void health(HttpExchange exchange) throws IOException {
        final NetworkSnapshot snapshot = data.snapshot();
        final ServerStatus status = new ServerStatus();
        status.modVersion = MTRApiSharetoweb.modVersion();
        status.mtrVersion = MTRApiSharetoweb.modVersion("mtr");
        status.provider = data.provider().name();
        status.mtrAvailable = data.available();
        status.bridgeDetail = data.available() ? data.provider().bindings().toString() : data.provider().unavailableReason();
        status.minecraftVersion = data.serverVersion();
        status.serverVersion = data.serverVersion();
        // 健康检查只需要人数，不必扫一遍列车
        status.playerCount = players.list(false).size();
        status.maxPlayers = players.maxPlayers();
        status.stationCount = snapshot.stations.size();
        status.routeCount = snapshot.routes.size();
        status.platformCount = snapshot.platforms.size();
        status.uptimeSeconds = (System.currentTimeMillis() - startedAt) / 1000L;
        status.serverTime = System.currentTimeMillis();
        Http.ok(exchange, status);
    }

    // ------------------------------------------------------------------ 线网

    private void network(HttpExchange exchange) throws IOException {
        final Map<String, String> params = Http.query(exchange);
        final NetworkSnapshot snapshot = data.snapshot();
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generatedAt", snapshot.generatedAt);
        payload.put("dimensions", snapshot.dimensions);
        payload.put("routes", filterRoutes(snapshot, params));
        payload.put("stations", filterStations(snapshot, params));
        payload.put("platforms", snapshot.platforms);
        Http.ok(exchange, payload);
    }

    private void routeList(HttpExchange exchange) throws IOException {
        final Map<String, String> params = Http.query(exchange);
        final List<RouteInfo> routes = filterRoutes(data.snapshot(), params);
        final int limit = Http.intParam(params, "limit", 500, 1, 5000);
        final int offset = Http.intParam(params, "offset", 0, 0, Integer.MAX_VALUE);
        Http.ok(exchange, paginate(routes, offset, limit));
    }

    private void routeDetail(HttpExchange exchange, String tail) throws IOException {
        final String idPart = tail.contains("/") ? tail.substring(0, tail.indexOf('/')) : tail;
        final RouteInfo route = findRoute(data.snapshot(), idPart);
        if (tail.endsWith("/stations")) {
            Http.ok(exchange, route.stations);
            return;
        }
        Http.ok(exchange, route);
    }

    private void stationList(HttpExchange exchange) throws IOException {
        final Map<String, String> params = Http.query(exchange);
        final List<StationInfo> stations = filterStations(data.snapshot(), params);
        final int limit = Http.intParam(params, "limit", 500, 1, 5000);
        final int offset = Http.intParam(params, "offset", 0, 0, Integer.MAX_VALUE);
        Http.ok(exchange, paginate(stations, offset, limit));
    }

    private void stationDetail(HttpExchange exchange, String tail) throws IOException {
        final String idPart = tail.contains("/") ? tail.substring(0, tail.indexOf('/')) : tail;
        final StationInfo station = findStation(data.snapshot(), idPart);
        if (tail.endsWith("/arrivals")) {
            arrivals(exchange, station, Http.query(exchange));
            return;
        }
        Http.ok(exchange, station);
    }

    // ------------------------------------------------------------------ 到站

    private void arrivals(HttpExchange exchange, StationInfo station, Map<String, String> params) throws IOException {
        final int limit = Http.intParam(params, "limit", 10, 1, 100);
        final boolean includeDeparted = Http.boolParam(params, "includeDeparted", false);
        final List<ArrivalInfo> arrivals = data.arrivals(station, limit, includeDeparted);

        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stationId", station.id);
        payload.put("stationName", station.name);
        payload.put("dimension", station.dimension);
        payload.put("count", arrivals.size());
        payload.put("arrivals", arrivals);
        Http.ok(exchange, payload);
    }

    // ------------------------------------------------------------------ 玩家与乘车

    private void playerDetail(HttpExchange exchange, String tail) throws IOException {
        final boolean rideOnly = tail.endsWith("/ride");
        final String key = rideOnly ? tail.substring(0, tail.length() - "/ride".length()) : tail;
        final PlayerInfo player = players.find(key, true);
        if (player == null) {
            throw ApiException.notFound("玩家不在线或不存在: " + key);
        }
        if (!rideOnly) {
            Http.ok(exchange, player);
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", player.uuid);
        payload.put("name", player.name);
        payload.put("dimension", player.dimension);
        payload.put("realtime", true);
        payload.put("generatedAt", System.currentTimeMillis());
        payload.put("ride", player.ride);
        Http.ok(exchange, payload);
    }

    /** 所有正在列车上的玩家。每次请求现读，可作为「谁在哪趟车」的实时看板数据源。 */
    private void rides(HttpExchange exchange) throws IOException {
        final List<Map<String, Object>> riding = new ArrayList<>();
        for (PlayerInfo player : players.list(true)) {
            if (!player.ride.riding) {
                continue;
            }
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("uuid", player.uuid);
            entry.put("name", player.name);
            entry.put("dimension", player.dimension);
            entry.put("ride", player.ride);
            riding.add(entry);
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("realtime", true);
        payload.put("generatedAt", System.currentTimeMillis());
        payload.put("count", riding.size());
        payload.put("players", riding);
        Http.ok(exchange, payload);
    }

    // ------------------------------------------------------------------ 调试

    private void debug(HttpExchange exchange) throws IOException {
        final NetworkSnapshot snapshot = data.snapshot();
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mtrAvailable", data.available());
        payload.put("provider", data.provider().name());
        payload.put("unavailableReason", data.provider().unavailableReason());
        payload.put("bridge", data.provider().bindings());
        payload.put("classPresence", classPresence());
        payload.put("counts", Map.of(
                "stations", snapshot.stations.size(),
                "routes", snapshot.routes.size(),
                "platforms", snapshot.platforms.size(),
                "ridingPlayers", data.rides().size()
        ));
        payload.put("bundle", bundleSummary());
        payload.put("config", configSummary());
        payload.put("uptimeSeconds", (System.currentTimeMillis() - startedAt) / 1000L);
        Http.ok(exchange, payload);
    }

    /** 聚合帧的健康状况：多久重建一次、最近一帧多旧、重建耗时、失败次数。 */
    private Map<String, Object> bundleSummary() {
        final Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("running", bundle.running());
        summary.put("intervalMillis", bundle.intervalMillis());
        summary.put("generatedAt", bundle.generatedAt());
        summary.put("ageMillis", bundle.ageMillis());
        summary.put("buildCount", bundle.buildCount());
        summary.put("failureCount", bundle.failureCount());
        summary.put("lastBuildMillis", bundle.lastBuildMillis());
        summary.put("lastError", bundle.lastError());
        return summary;
    }

    private Map<String, Object> classPresence() {
        final Map<String, Object> presence = new LinkedHashMap<>();
        for (String name : new String[]{
                "mtr.data.RailwayData",
                "mtr.data.DataCache",
                "mtr.data.Station",
                "mtr.data.Route",
                "mtr.data.Siding",
                "mtr.data.TrainServer",
                "org.mtr.core.data.Data",
                "org.mtr.core.data.Siding",
                "org.mtr.core.data.Vehicle",
                "org.mtr.core.data.VehicleExtraData",
                "org.mtr.core.data.VehicleRidingEntity",
                "org.mtr.core.operation.ArrivalResponse",
                "org.mtr.core.simulation.Simulator",
                "org.mtr.core.Main",
                "org.mtr.mod.Init"
        }) {
            boolean found;
            try {
                Class.forName(name);
                found = true;
            } catch (Throwable throwable) {
                found = false;
            }
            presence.put(name, found);
        }
        return presence;
    }

    private Map<String, Object> configSummary() {
        final Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("port", config.port);
        summary.put("bindAddress", config.bindAddress);
        summary.put("enabled", config.enabled);
        summary.put("tokenConfigured", config.hasToken());
        summary.put("allowCors", config.allowCors);
        summary.put("snapshotCacheMillis", config.snapshotCacheMillis);
        summary.put("requestTimeoutMillis", config.requestTimeoutMillis);
        summary.put("refreshIntervalMillis", config.refreshIntervalMillis);
        summary.put("includeArrivalsInBundle", config.includeArrivalsInBundle);
        summary.put("bundleArrivalsPerStation", config.bundleArrivalsPerStation);
        summary.put("bundleMaxStationsWithArrivals", config.bundleMaxStationsWithArrivals);
        summary.put("includeHiddenRoutes", config.includeHiddenRoutes);
        summary.put("includePlayerCoordinates", config.includePlayerCoordinates);
        return summary;
    }

    // ------------------------------------------------------------------ 查询辅助

    private List<RouteInfo> filterRoutes(NetworkSnapshot snapshot, Map<String, String> params) {
        final String mode = Http.str(params, "transportMode", "");
        final String keyword = Http.str(params, "q", "").toLowerCase(Locale.ROOT);
        final boolean includeHidden = Http.boolParam(params, "includeHidden", config.includeHiddenRoutes);
        final List<RouteInfo> result = new ArrayList<>();
        for (RouteInfo route : snapshot.routes) {
            if (!includeHidden && route.hidden) {
                continue;
            }
            if (!mode.isEmpty() && !route.transportMode.equalsIgnoreCase(mode)) {
                continue;
            }
            if (!keyword.isEmpty() && !route.name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            result.add(route);
        }
        return result;
    }

    private List<StationInfo> filterStations(NetworkSnapshot snapshot, Map<String, String> params) {
        final String mode = Http.str(params, "transportMode", "");
        final String dimension = Http.str(params, "dimension", "");
        final String keyword = Http.str(params, "q", "").toLowerCase(Locale.ROOT);
        final boolean interchangeOnly = Http.boolParam(params, "interchangeOnly", false);
        final List<StationInfo> result = new ArrayList<>();
        for (StationInfo station : snapshot.stations) {
            if (interchangeOnly && !station.interchange) {
                continue;
            }
            if (!mode.isEmpty() && !station.transportMode.equalsIgnoreCase(mode)) {
                continue;
            }
            if (!dimension.isEmpty() && !station.dimension.equalsIgnoreCase(dimension)) {
                continue;
            }
            if (!keyword.isEmpty() && !station.name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            result.add(station);
        }
        return result;
    }

    private RouteInfo findRoute(NetworkSnapshot snapshot, String key) {
        try {
            final RouteInfo route = snapshot.routeIndex.get(Long.parseLong(key.trim()));
            if (route != null) {
                return route;
            }
            throw ApiException.notFound("线路不存在: " + key);
        } catch (NumberFormatException exception) {
            final String keyword = key.trim().toLowerCase(Locale.ROOT);
            for (RouteInfo route : snapshot.routes) {
                if (route.name.toLowerCase(Locale.ROOT).equals(keyword)) {
                    return route;
                }
            }
            for (RouteInfo route : snapshot.routes) {
                if (route.name.toLowerCase(Locale.ROOT).contains(keyword)) {
                    return route;
                }
            }
            throw ApiException.notFound("线路不存在: " + key);
        }
    }

    private StationInfo findStation(NetworkSnapshot snapshot, String key) {
        try {
            final StationInfo station = snapshot.stationIndex.get(Long.parseLong(key.trim()));
            if (station != null) {
                return station;
            }
            throw ApiException.notFound("车站不存在: " + key);
        } catch (NumberFormatException exception) {
            final String keyword = key.trim().toLowerCase(Locale.ROOT);
            for (StationInfo station : snapshot.stations) {
                if (station.name.toLowerCase(Locale.ROOT).equals(keyword)) {
                    return station;
                }
            }
            for (StationInfo station : snapshot.stations) {
                if (station.name.toLowerCase(Locale.ROOT).contains(keyword)) {
                    return station;
                }
            }
            throw ApiException.notFound("车站不存在: " + key);
        }
    }

    private <T> List<T> paginate(List<T> source, int offset, int limit) {
        if (offset >= source.size()) {
            return List.of();
        }
        return source.subList(offset, Math.min(source.size(), offset + limit));
    }
}
