package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ArrivalInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlatformInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlayerInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteRef;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationRef;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零依赖自检：用一份合成线网验证聚合帧（/api/v1/all）的结构、体积与序列化耗时。
 * <p>
 * 不启动 Minecraft，也不依赖 MTR —— 只跑 {@link BundlePayload} + Gson，
 * 因为这两步才是每 2 秒真正在后台线程上反复执行的成本。
 * <pre>
 * ./gradlew compileTestJava --offline
 * java -cp build/classes/java/main:build/classes/java/test ...web.BundleShapeCheck
 * </pre>
 */
public final class BundleShapeCheck {

    private static final int ROUTES = 80;
    private static final int STATIONS = 300;
    private static final int PLAYERS = 60;
    private static final int RIDING = 20;
    private static final int ARRIVAL_STATIONS = 150;
    private static final int ARRIVALS_PER_STATION = 3;

    public static void main(String[] args) {
        final NetworkSnapshot snapshot = buildNetwork();
        final List<PlayerInfo> players = buildPlayers();
        final Map<String, List<ArrivalInfo>> arrivals = buildArrivals();

        final Map<String, Object> status = new LinkedHashMap<>();
        status.put("modVersion", "1.0-SNAPSHOT");
        status.put("mtrVersion", "4.0.5");
        status.put("provider", "MTR 4.x");
        status.put("mtrAvailable", true);
        status.put("minecraftVersion", "1.20.1");
        status.put("maxPlayers", 20);

        byte[] last = null;
        long best = Long.MAX_VALUE;
        long worst = 0;
        for (int round = 0; round < 8; round++) {
            final long begin = System.nanoTime();
            final Map<String, Object> payload = BundlePayload.build(
                    snapshot, snapshot.routes, players, arrivals, status, 2000);
            final long generated = System.currentTimeMillis();
            final String json = "{\"ok\":true,\"serverTime\":" + generated + ",\"data\":"
                    + Json.GSON.toJson(payload) + "}";
            last = json.getBytes(StandardCharsets.UTF_8);
            final long millis = (System.nanoTime() - begin) / 1_000_000L;
            best = Math.min(best, millis);
            worst = Math.max(worst, millis);
        }

        final Map<String, Object> payload = BundlePayload.build(
                snapshot, snapshot.routes, players, arrivals, status, 2000);
        check(payload.keySet().toString().equals(
                "[generatedAt, refreshIntervalMillis, realtime, status, dimensions, counts, routes, stations, platforms, arrivals, players]"),
                "顶层字段顺序不对: " + payload.keySet());

        @SuppressWarnings("unchecked")
        final Map<String, Object> counts = (Map<String, Object>) payload.get("counts");
        check(counts.get("routes").equals(ROUTES), "线路数不对: " + counts.get("routes"));
        check(counts.get("stations").equals(STATIONS), "车站数不对: " + counts.get("stations"));
        check(counts.get("players").equals(PLAYERS), "玩家数不对: " + counts.get("players"));
        check(counts.get("ridingPlayers").equals(RIDING), "在车玩家数不对: " + counts.get("ridingPlayers"));
        check(counts.get("stationsWithArrivals").equals(ARRIVAL_STATIONS), "有到站的车站数不对: " + counts.get("stationsWithArrivals"));

        final List<RouteInfo> routes = snapshot.routes;
        check(routes.get(0).stations.size() == 12, "站序数量不对");
        check(routes.get(0).stations.get(3).index == 3, "站序 index 不对");

        final String json = new String(last, StandardCharsets.UTF_8);
        check(json.contains("\"stations\":[{\"stationId\":"), "站序未正确序列化");
        check(json.contains("\"connections\":["), "换乘站信息未序列化");
        check(json.contains("\"exits\":["), "出口信息未序列化");
        check(json.contains("\"ride\":{\"riding\":true"), "乘车状态未序列化");
        check(json.contains("\"arrivalTimeIso\":"), "到站 ISO 时间未序列化");

        System.out.println("=== 聚合帧自检 ===");
        System.out.printf("规模: %d 线路 / %d 车站 / %d 站台 / %d 玩家（%d 在车）/ %d 站到站%n",
                ROUTES, STATIONS, snapshot.platforms.size(), PLAYERS, RIDING, ARRIVAL_STATIONS);
        System.out.printf("帧体积: %.1f KB（%d 字节）%n", last.length / 1024.0, last.length);
        System.out.printf("序列化耗时: 最快 %dms / 最慢 %dms（含组装 + Gson + UTF-8 编码）%n", best, worst);
        System.out.printf("counts: %s%n", counts);
        System.out.println("样例线路: " + Json.GSON.toJson(routes.get(0)).substring(0, Math.min(420,
                Json.GSON.toJson(routes.get(0)).length())) + " ...");
        System.out.println("样例车站: " + Json.GSON.toJson(snapshot.stations.get(0)).substring(0, Math.min(420,
                Json.GSON.toJson(snapshot.stations.get(0)).length())) + " ...");
        System.out.println("样例到站: " + Json.GSON.toJson(arrivals.values().iterator().next().get(0)));
        System.out.println("全部检查通过");
    }

    private static NetworkSnapshot buildNetwork() {
        final NetworkSnapshot snapshot = new NetworkSnapshot();
        snapshot.dimensions.add("minecraft:overworld");

        for (int i = 0; i < ROUTES; i++) {
            final RouteInfo route = new RouteInfo();
            route.id = 1000 + i;
            route.name = "测试线路 " + (i + 1);
            route.color = 0x3366FF + i * 977;
            route.colorHex = RouteRef.toHex(route.color);
            route.transportMode = "TRAIN";
            route.dimension = "minecraft:overworld";
            route.routeType = i % 5 == 0 ? "LIGHT_RAIL" : "NORMAL";
            route.lightRail = "LIGHT_RAIL".equals(route.routeType);
            route.stationCount = 12;
            for (int j = 0; j < 12; j++) {
                final long stationId = 100 + (i * 3 + j) % STATIONS;
                route.platformIds.add(stationId * 10);
                route.stations.add(new RouteInfo.StationStop(stationId, "测试车站 " + stationId, j,
                        j == 11 ? "终点站方向" : ""));
            }
            snapshot.routes.add(route);
        }

        for (int i = 0; i < STATIONS; i++) {
            final long id = 100 + i;
            final StationInfo station = new StationInfo();
            station.id = id;
            station.name = "测试车站 " + id;
            station.color = 0x888888;
            station.colorHex = "#888888";
            station.transportMode = "TRAIN";
            station.dimension = "minecraft:overworld";
            station.zone = i % 4;
            station.x = 1000 + i * 13;
            station.z = -500 + i * 7;
            station.minX = (int) station.x - 6;
            station.minZ = (int) station.z - 6;
            station.maxX = (int) station.x + 6;
            station.maxZ = (int) station.z + 6;
            station.platformIds.add(id * 10);
            station.platformIds.add(id * 10 + 1);
            station.routes.add(new RouteRef(1000 + i % ROUTES, "测试线路 " + (i % ROUTES + 1), 0x3366FF, "TRAIN"));
            station.routes.add(new RouteRef(1000 + (i + 7) % ROUTES, "测试线路 " + ((i + 7) % ROUTES + 1), 0xFF6633, "TRAIN"));
            station.interchange = true;
            station.connections.add(new StationRef(100 + (i + 1) % STATIONS, "测试车站 " + (100 + (i + 1) % STATIONS)));
            final StationInfo.ExitInfo exit = new StationInfo.ExitInfo();
            exit.parent = "A" + (i % 3 + 1);
            exit.destinations.add("测试大厦");
            exit.destinations.add("测试公园");
            station.exits.add(exit);
            snapshot.stations.add(station);

            final PlatformInfo platformA = new PlatformInfo();
            platformA.id = id * 10;
            platformA.name = "1";
            platformA.stationId = id;
            platformA.stationName = station.name;
            platformA.transportMode = "TRAIN";
            platformA.dimension = station.dimension;
            platformA.x = station.x;
            platformA.y = 64;
            platformA.z = station.z;
            platformA.dwellTime = 10;
            snapshot.platforms.add(platformA);

            final PlatformInfo platformB = new PlatformInfo();
            platformB.id = id * 10 + 1;
            platformB.name = "2";
            platformB.stationId = id;
            platformB.stationName = station.name;
            platformB.transportMode = "TRAIN";
            platformB.dimension = station.dimension;
            platformB.x = station.x + 8;
            platformB.y = 64;
            platformB.z = station.z;
            platformB.dwellTime = 10;
            snapshot.platforms.add(platformB);
        }

        snapshot.reindex();
        return snapshot;
    }

    private static List<PlayerInfo> buildPlayers() {
        final List<PlayerInfo> players = new ArrayList<>();
        for (int i = 0; i < PLAYERS; i++) {
            final PlayerInfo player = new PlayerInfo();
            player.uuid = String.format("00000000-0000-0000-0000-%012d", i);
            player.name = "测试玩家" + i;
            player.displayName = player.name;
            player.dimension = "minecraft:overworld";
            player.x = 1000 + i;
            player.y = 64;
            player.z = -500 + i;
            player.yaw = 90;
            player.pitch = 0;
            player.ping = 30 + i;
            player.gameMode = "SURVIVAL";
            player.operator = i == 0;
            player.health = 20.0F;

            if (i < RIDING) {
                final RideInfo ride = new RideInfo();
                ride.riding = true;
                ride.onRoute = true;
                ride.vehicleId = 5000 + i;
                ride.sidingId = 7000 + i;
                ride.depotId = 8000 + i;
                ride.departureIndex = 3;
                ride.ridingCar = i % 4;
                ride.driver = i == 0;
                ride.trainType = "A-Train";
                ride.trainCars = 4;
                ride.speed = 12.5;
                ride.doorsOpen = false;
                ride.atStation = false;
                ride.railProgress = 1234.5;
                ride.routeId = 1000 + i % ROUTES;
                ride.routeName = "测试线路 " + (i % ROUTES + 1);
                ride.routeColorHex = "#3366FF";
                ride.routeType = "NORMAL";
                ride.destination = "测试车站 210";
                ride.stationId = 100 + i;
                ride.stationName = "测试车站 " + (100 + i);
                ride.platformId = (100 + i) * 10;
                ride.previousStationId = 100 + i - 1;
                ride.previousStationName = "测试车站 " + (100 + i - 1);
                ride.nextStationId = 100 + i + 1;
                ride.nextStationName = "测试车站 " + (100 + i + 1);
                ride.nextPlatformId = (100 + i + 1) * 10;
                ride.setDeparture(System.currentTimeMillis() + 45_000L, System.currentTimeMillis());
                ride.updatedAt = System.currentTimeMillis();
                player.ride = ride;
            }
            players.add(player);
        }
        return players;
    }

    private static Map<String, List<ArrivalInfo>> buildArrivals() {
        final Map<String, List<ArrivalInfo>> arrivals = new LinkedHashMap<>();
        final long now = System.currentTimeMillis();
        for (int i = 0; i < ARRIVAL_STATIONS; i++) {
            final long stationId = 100 + i;
            final List<ArrivalInfo> rows = new ArrayList<>();
            for (int j = 0; j < ARRIVALS_PER_STATION; j++) {
                final ArrivalInfo arrival = new ArrivalInfo();
                arrival.stationId = stationId;
                arrival.stationName = "测试车站 " + stationId;
                arrival.platformId = stationId * 10 + (j % 2);
                arrival.platformName = String.valueOf(j % 2 + 1);
                arrival.routeId = 1000 + (i + j) % ROUTES;
                arrival.routeName = "测试线路 " + ((i + j) % ROUTES + 1);
                arrival.routeColorHex = "#3366FF";
                arrival.destination = "测试车站 210";
                arrival.transportMode = "TRAIN";
                arrival.dimension = "minecraft:overworld";
                arrival.arrivalTime = now + (j + 1) * 90_000L;
                arrival.arrivalTimeIso = Instant.ofEpochMilli(arrival.arrivalTime).toString();
                arrival.secondsUntil = (j + 1) * 90L;
                arrival.minutesUntil = (j + 1) * 1.5;
                arrival.trainCars = 4;
                arrival.currentStationIndex = j;
                arrival.realtime = true;
                rows.add(arrival);
            }
            arrivals.put(String.valueOf(stationId), rows);
        }
        return arrivals;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("自检失败: " + message);
        }
    }
}
