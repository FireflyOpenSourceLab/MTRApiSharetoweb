package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlatformInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteRef;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ScheduleRow;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationRef;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MTR 3.x 数据来源（包名 {@code mtr.data}）。
 * <p>
 * MTR 只以运行时 mod 的形式存在，所以这里全部走反射，并在初始化阶段把绑定结果记录到
 * {@link #bindings()}，方便通过 /api/v1/debug 排查「为什么接口是空的」。
 * <p>
 * 关键事实（来自 MTR 3.x 源码）：
 * <ul>
 *   <li>{@code mtr.data.RailwayData.getInstance(World)} 是维度级单例</li>
 *   <li>{@code railwayData.stations / platforms / routes} 是 public 集合</li>
 *   <li>{@code railwayData.dataCache.platformIdToStation} 给出站台到车站的映射</li>
 *   <li>{@code dataCache.stationIdToConnectingStations} 给出区域重叠（可换乘）的车站</li>
 *   <li>{@code getSchedulesAtPlatform(long)} 返回 {@code ScheduleEntry} 列表，含 arrivalMillis</li>
 * </ul>
 */
public final class MtrBridge implements MtrProvider {

    private static final String[] RAILWAY_DATA_CLASSES = {"mtr.data.RailwayData", "org.mtr.data.RailwayData"};
    private static final String[] PLATFORM_CLASSES = {"mtr.data.Platform", "mtr.data.SavedRailBase"};
    private static final String[] AREA_CLASSES = {"mtr.data.AreaBase", "mtr.data.Station"};
    /** 判定「已到达某个停站段」的里程容差（格）。列车停稳时 railProgress 会与站台里程有几厘米误差。 */
    private static final double STOP_TOLERANCE = 0.75;

    private final MinecraftServer server;
    private final Map<String, String> bindings = new LinkedHashMap<>();
    private String unavailableReason;

    private Method getInstance;
    private Field dataCacheField;
    private Field stationsField;
    private Field platformsField;
    private Field routesField;
    private Field sidingsField;
    private Field routeIdMapField;
    private Field trainsField;
    private Field platformIdToStationField;
    private Field connectingStationsField;
    private Method getMidPos;
    private Method getCenter;
    private Method getSchedulesAtPlatform;
    private Method getSchedulesForStation;

    public MtrBridge(MinecraftServer server) {
        this.server = server;
        try {
            init();
        } catch (Throwable throwable) {
            unavailableReason = MtrReflect.rootMessage(throwable);
        }
    }

    private void init() {
        final Class<?> railwayDataClass = MtrReflect.loadClass(RAILWAY_DATA_CLASSES);
        if (railwayDataClass == null) {
            throw new MtrUnavailableException("未找到 mtr.data.RailwayData（MTR 3.x 的包名）");
        }
        bindings.put("railwayData", railwayDataClass.getName());

        getInstance = MtrReflect.findMethod(railwayDataClass, "getInstance", World.class);
        if (getInstance == null) {
            throw new MtrUnavailableException("RailwayData.getInstance(World) 不存在，MTR 版本可能不兼容");
        }

        dataCacheField = requireField(railwayDataClass, "dataCache");
        // 3.x 各小版本把集合放在 RailwayData 或 DataCache 上都出现过，两处都找。
        final Class<?> cacheClass = dataCacheField.getType();
        stationsField = requireField(railwayDataClass, cacheClass, "stations");
        platformsField = requireField(railwayDataClass, cacheClass, "platforms");
        routesField = requireField(railwayDataClass, cacheClass, "routes");

        platformIdToStationField = MtrReflect.findField(cacheClass, "platformIdToStation");
        connectingStationsField = MtrReflect.findField(cacheClass, "stationIdToConnectingStations");

        // 乘车状态需要：RailwayData.sidings（public）→ Siding.trains（private）→ TrainServer
        sidingsField = MtrReflect.findField(railwayDataClass, "sidings");
        routeIdMapField = MtrReflect.findField(cacheClass, "routeIdMap");
        final Class<?> sidingClass = MtrReflect.loadClass("mtr.data.Siding");
        trainsField = MtrReflect.findField(sidingClass, "trains");

        getMidPos = MtrReflect.findMethod(MtrReflect.loadClass(PLATFORM_CLASSES), "getMidPos");
        getCenter = MtrReflect.findMethod(MtrReflect.loadClass(AREA_CLASSES), "getCenter");
        getSchedulesAtPlatform = findMethodOnBoth(railwayDataClass, cacheClass, "getSchedulesAtPlatform", long.class);
        getSchedulesForStation = findMethodOnBoth(railwayDataClass, cacheClass, "getSchedulesForStation", Map.class, long.class);

        bindings.put("schedulesAtPlatform", getSchedulesAtPlatform != null ? "ok" : "缺失");
        bindings.put("schedulesForStation", getSchedulesForStation != null ? "ok" : "缺失");
        bindings.put("platformIdToStation", platformIdToStationField != null ? "ok" : "缺失（改用区域包含判定）");
        bindings.put("stationIdToConnectingStations", connectingStationsField != null ? "ok" : "缺失（换乘站只保留线路信息）");
        bindings.put("sidings", sidingsField != null ? "ok" : "缺失（乘车状态不可用）");
        bindings.put("siding.trains", trainsField != null ? "ok" : "缺失（乘车状态不可用）");
        bindings.put("routeIdMap", routeIdMapField != null ? "ok" : "缺失（乘车状态缺少线路名）");
    }

    private Field requireField(Class<?> type, String name) {
        final Field field = MtrReflect.findField(type, name);
        if (field == null) {
            throw new MtrUnavailableException("MTR 类 " + type.getSimpleName() + " 缺少字段 " + name);
        }
        return field;
    }

    /** 主类找不到时去 DataCache 找。 */
    private Field requireField(Class<?> primary, Class<?> secondary, String name) {
        final Field field = MtrReflect.findField(primary, name);
        if (field != null) {
            return field;
        }
        return requireField(secondary, name);
    }

    private Method findMethodOnBoth(Class<?> primary, Class<?> secondary, String name, Class<?>... params) {
        final Method method = MtrReflect.findMethod(primary, name, params);
        return method != null ? method : MtrReflect.findMethod(secondary, name, params);
    }

    /** 字段/方法的宿主对象：声明在 RailwayData 上就用它，否则用它的 dataCache。 */
    private Object host(Object railwayData, Class<?> declaringClass) {
        if (railwayData == null || declaringClass == null) {
            return null;
        }
        return declaringClass.isInstance(railwayData) ? railwayData : MtrReflect.get(dataCacheField, railwayData);
    }

    private Object invokeOnRailway(Object railwayData, Method method, Object... args) {
        if (method == null) {
            return null;
        }
        return MtrReflect.invoke(method, host(railwayData, method.getDeclaringClass()), args);
    }

    @Override
    public String name() {
        return "MTR 3.x";
    }

    @Override
    public boolean available() {
        return unavailableReason == null;
    }

    @Override
    public String unavailableReason() {
        return unavailableReason == null ? "" : unavailableReason;
    }

    @Override
    public Map<String, String> bindings() {
        return Collections.unmodifiableMap(bindings);
    }

    @Override
    public NetworkSnapshot snapshot() {
        final NetworkSnapshot merged = new NetworkSnapshot();
        if (!available()) {
            return merged;
        }
        for (ServerWorld level : server.getWorlds()) {
            try {
                merged.merge(readNetwork(level));
            } catch (RuntimeException exception) {
                // 单个维度读失败不影响其他维度
                bindings.put("dimensionError:" + level.getRegistryKey().getValue(), MtrReflect.rootMessage(exception));
            }
        }
        merged.reindex();
        return merged;
    }

    /** 读取一个维度的线网快照。必须在服务端主线程调用。 */
    public NetworkSnapshot readNetwork(ServerWorld level) {
        final NetworkSnapshot snapshot = new NetworkSnapshot();
        final String dimension = level.getRegistryKey().getValue().toString();
        snapshot.dimensions.add(dimension);

        final Object railwayData = railwayData(level);
        if (railwayData == null) {
            snapshot.reindex();
            return snapshot;
        }

        final Map<Long, Object> platformToStation = readPlatformToStation(railwayData);
        final Map<Long, StationInfo> stations = readStations(railwayData, dimension);
        final Map<Long, PlatformInfo> platforms = readPlatforms(railwayData, dimension, platformToStation, stations);
        final List<RouteInfo> routes = readRoutes(railwayData, dimension, platforms, stations);
        readConnections(railwayData, stations);

        snapshot.stations.addAll(stations.values());
        snapshot.platforms.addAll(platforms.values());
        snapshot.routes.addAll(routes);
        snapshot.reindex();
        return snapshot;
    }

    private Object railwayData(ServerWorld level) {
        try {
            return getInstance.invoke(null, level);
        } catch (Exception exception) {
            throw new MtrUnavailableException("无法读取 MTR 线网数据: " + MtrReflect.rootMessage(exception), exception);
        }
    }

    private Map<Long, Object> readPlatformToStation(Object railwayData) {
        final Map<Long, Object> result = new LinkedHashMap<>();
        if (platformIdToStationField == null) {
            return result;
        }
        final Object cache = MtrReflect.get(dataCacheField, railwayData);
        final Map<?, ?> map = MtrReflect.asMap(MtrReflect.get(platformIdToStationField, cache));
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            final long platformId = MtrReflect.toLong(entry.getKey());
            if (platformId != 0 && entry.getValue() != null) {
                result.put(platformId, entry.getValue());
            }
        }
        return result;
    }

    private Map<Long, StationInfo> readStations(Object railwayData, String dimension) {
        final Map<Long, StationInfo> stations = new LinkedHashMap<>();
        for (Object station : collection(stationsField, railwayData)) {
            final long id = MtrReflect.idOf(station);
            if (id == 0) {
                continue;
            }
            final StationInfo info = new StationInfo();
            info.id = id;
            info.name = MtrReflect.nameOf(station);
            info.color = MtrReflect.readInt(station, 0, "color");
            info.colorHex = RouteRef.toHex(info.color);
            info.transportMode = MtrReflect.enumName(MtrReflect.read(station, "transportMode"));
            info.dimension = dimension;
            info.zone = MtrReflect.readInt(station, 0, "zone");

            final Object corner1 = MtrReflect.read(station, "corner1");
            final Object corner2 = MtrReflect.read(station, "corner2");
            info.minX = Math.min(cornerValue(corner1, true), cornerValue(corner2, true));
            info.maxX = Math.max(cornerValue(corner1, true), cornerValue(corner2, true));
            info.minZ = Math.min(cornerValue(corner1, false), cornerValue(corner2, false));
            info.maxZ = Math.max(cornerValue(corner1, false), cornerValue(corner2, false));

            final BlockPos center = getCenter == null ? null : asBlockPos(MtrReflect.invoke(getCenter, station));
            info.x = center != null ? center.getX() : (info.minX + info.maxX) / 2.0;
            info.z = center != null ? center.getZ() : (info.minZ + info.maxZ) / 2.0;

            final Map<?, ?> exits = MtrReflect.asMap(MtrReflect.read(station, "exits"));
            for (Map.Entry<?, ?> entry : exits.entrySet()) {
                final StationInfo.ExitInfo exit = new StationInfo.ExitInfo();
                exit.parent = String.valueOf(entry.getKey());
                for (Object destination : MtrReflect.asCollection(entry.getValue())) {
                    exit.destinations.add(String.valueOf(destination));
                }
                info.exits.add(exit);
            }
            info.exits.sort(Comparator.comparing(exit -> exit.parent));

            stations.put(id, info);
        }
        return stations;
    }

    private Map<Long, PlatformInfo> readPlatforms(Object railwayData, String dimension,
                                                  Map<Long, Object> platformToStation,
                                                  Map<Long, StationInfo> stations) {
        final Map<Long, PlatformInfo> platforms = new LinkedHashMap<>();
        for (Object platform : collection(platformsField, railwayData)) {
            final long id = MtrReflect.idOf(platform);
            if (id == 0) {
                continue;
            }
            final PlatformInfo info = new PlatformInfo();
            info.id = id;
            info.name = MtrReflect.nameOf(platform);
            info.transportMode = MtrReflect.enumName(MtrReflect.read(platform, "transportMode"));
            info.dimension = dimension;
            info.dwellTime = MtrReflect.readInt(platform, 0, "dwellTime");

            final BlockPos midPos = getMidPos == null ? null : asBlockPos(MtrReflect.invoke(getMidPos, platform));
            if (midPos != null) {
                info.x = midPos.getX();
                info.y = midPos.getY();
                info.z = midPos.getZ();
            }

            final Object station = platformToStation.get(id);
            if (station != null) {
                info.stationId = MtrReflect.idOf(station);
                info.stationName = MtrReflect.nameOf(station);
            } else if (midPos != null) {
                // dataCache 尚未 sync 时的兜底：用车站矩形范围反查
                for (StationInfo candidate : stations.values()) {
                    if (candidate.transportMode.equals(info.transportMode)
                            && candidate.minX <= midPos.getX() && midPos.getX() <= candidate.maxX
                            && candidate.minZ <= midPos.getZ() && midPos.getZ() <= candidate.maxZ) {
                        info.stationId = candidate.id;
                        info.stationName = candidate.name;
                        break;
                    }
                }
            }

            final StationInfo stationInfo = stations.get(info.stationId);
            if (stationInfo != null) {
                stationInfo.platformIds.add(id);
            }
            platforms.put(id, info);
        }
        return platforms;
    }

    private List<RouteInfo> readRoutes(Object railwayData, String dimension,
                                       Map<Long, PlatformInfo> platforms, Map<Long, StationInfo> stations) {
        final List<RouteInfo> result = new ArrayList<>();
        for (Object route : collection(routesField, railwayData)) {
            final long id = MtrReflect.idOf(route);
            if (id == 0) {
                continue;
            }
            final RouteInfo info = new RouteInfo();
            info.id = id;
            info.name = MtrReflect.nameOf(route);
            info.color = MtrReflect.readInt(route, 0, "color");
            info.colorHex = RouteRef.toHex(info.color);
            info.transportMode = MtrReflect.enumName(MtrReflect.read(route, "transportMode"));
            info.dimension = dimension;
            info.routeType = MtrReflect.enumName(MtrReflect.read(route, "routeType"));
            info.lightRail = MtrReflect.readBoolean(route, false, "isLightRailRoute");
            info.lightRailRouteNumber = MtrReflect.readString(route, "", "lightRailRouteNumber");
            info.hidden = MtrReflect.readBoolean(route, false, "isHidden");
            info.circularState = MtrReflect.enumName(MtrReflect.read(route, "circularState"));

            final Set<Long> seenStations = new HashSet<>();
            int order = 0;
            for (Object routePlatform : MtrReflect.asCollection(MtrReflect.read(route, "platformIds"))) {
                final long platformId = MtrReflect.readLong(routePlatform, 0L, "platformId", "id");
                if (platformId == 0) {
                    continue;
                }
                final String customDestination = MtrReflect.readString(routePlatform, "", "customDestination");
                info.platformIds.add(platformId);
                final PlatformInfo platform = platforms.get(platformId);
                final long stationId = platform == null ? 0 : platform.stationId;
                if (stationId != 0 && seenStations.add(stationId)) {
                    final String stationName = platform.stationName == null ? "" : platform.stationName;
                    info.stations.add(new RouteInfo.StationStop(stationId, stationName, order, customDestination));
                    order++;
                }
            }
            info.stationCount = info.stations.size();

            final RouteRef routeRef = new RouteRef(info.id, info.name, info.color, info.transportMode);
            for (RouteInfo.StationStop stop : info.stations) {
                final StationInfo station = stations.get(stop.stationId);
                if (station != null && station.routes.stream().noneMatch(existing -> existing.id == id)) {
                    station.routes.add(routeRef);
                }
            }
            result.add(info);
        }
        return result;
    }

    private void readConnections(Object railwayData, Map<Long, StationInfo> stations) {
        if (connectingStationsField != null) {
            final Object cache = MtrReflect.get(dataCacheField, railwayData);
            final Map<?, ?> map = MtrReflect.asMap(MtrReflect.get(connectingStationsField, cache));
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                final long fromId = MtrReflect.toLong(entry.getKey());
                final StationInfo from = stations.get(fromId);
                if (from == null) {
                    continue;
                }
                final Set<Long> added = new LinkedHashSet<>();
                for (Object other : MtrReflect.asCollection(entry.getValue())) {
                    final long toId = MtrReflect.toLong(other);
                    if (toId == 0 || toId == fromId || !added.add(toId)) {
                        continue;
                    }
                    final StationInfo target = stations.get(toId);
                    from.connections.add(new StationRef(toId, target == null ? "" : target.name));
                }
                from.connections.sort(Comparator.comparing(ref -> ref.name, String.CASE_INSENSITIVE_ORDER));
            }
        }
        for (StationInfo station : stations.values()) {
            station.routes.sort(Comparator.comparing(ref -> ref.name, String.CASE_INSENSITIVE_ORDER));
            station.interchange = station.routes.size() >= 2;
            station.platformIds.sort(Comparator.naturalOrder());
        }
    }

    @Override
    public List<ScheduleRow> schedules(String dimension, long stationId) {
        if (!available()) {
            return Collections.emptyList();
        }
        final ServerWorld level = findLevel(dimension);
        if (level == null) {
            return Collections.emptyList();
        }
        final List<ScheduleRow> rows = new ArrayList<>();
        final Object railwayData = railwayData(level);
        if (railwayData == null) {
            return rows;
        }

        if (getSchedulesAtPlatform != null) {
            for (long platformId : platformsOf(railwayData, stationId)) {
                appendSchedules(rows, platformId, invokeOnRailway(railwayData, getSchedulesAtPlatform, platformId));
            }
        } else if (getSchedulesForStation != null) {
            final Map<Long, List<Object>> schedules = new LinkedHashMap<>();
            invokeOnRailway(railwayData, getSchedulesForStation, schedules, stationId);
            for (Map.Entry<Long, List<Object>> entry : schedules.entrySet()) {
                appendSchedules(rows, entry.getKey(), entry.getValue());
            }
        }
        rows.sort(Comparator.comparingLong(row -> row.arrivalMillis));
        return rows;
    }

    private ServerWorld findLevel(String dimension) {
        for (ServerWorld level : server.getWorlds()) {
            if (level.getRegistryKey().getValue().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private List<Long> platformsOf(Object railwayData, long stationId) {
        final List<Long> platformIds = new ArrayList<>();
        for (Map.Entry<Long, Object> entry : readPlatformToStation(railwayData).entrySet()) {
            if (MtrReflect.idOf(entry.getValue()) == stationId) {
                platformIds.add(entry.getKey());
            }
        }
        platformIds.sort(Comparator.naturalOrder());
        return platformIds;
    }

    private void appendSchedules(List<ScheduleRow> rows, long platformId, Object schedules) {
        for (Object entry : MtrReflect.asCollection(schedules)) {
            final long arrivalMillis = MtrReflect.readLong(entry, 0L, "arrivalMillis", "arrivalTime");
            if (arrivalMillis == 0) {
                continue;
            }
            rows.add(new ScheduleRow(
                    platformId,
                    MtrReflect.readLong(entry, 0L, "routeId"),
                    arrivalMillis,
                    MtrReflect.readInt(entry, 0, "trainCars"),
                    MtrReflect.readInt(entry, 0, "currentStationIndex")
            ));
            // MTR 3.x 的 ScheduleEntry 只有到站时刻，没有单独的发车时刻
            rows.get(rows.size() - 1).departureMillis = arrivalMillis;
        }
    }

    // ------------------------------------------------------------------ 乘车状态（实时，不缓存）

    /**
     * MTR 3.x 的列车挂在 {@code Siding.trains}（私有字段）上，乘客是
     * {@code Train.ridingEntities} 里的玩家 UUID。
     * <p>
     * 本站 / 下一站由 {@code Train.path} 的停站段（{@code dwellTime > 0}）、
     * {@code distances} 的累计里程和 {@code Train.railProgress} 三者共同推出，
     * 再借 {@code dataCache.platformIdToStation} 换成车站。
     */
    @Override
    public Map<String, RideInfo> rides() {
        final Map<String, RideInfo> result = new LinkedHashMap<>();
        if (!available() || sidingsField == null || trainsField == null) {
            return result;
        }
        final long now = System.currentTimeMillis();
        // 同一站台同一线路的下一班只查一次
        final Map<String, Long> departureMemo = new HashMap<>();

        for (ServerWorld level : server.getWorlds()) {
            final Object railwayData = railwayData(level);
            if (railwayData == null) {
                continue;
            }
            final String dimension = level.getRegistryKey().getValue().toString();
            final Map<Long, Object> platformToStation = readPlatformToStation(railwayData);
            final Map<?, ?> routeIdMap = routeIdMapField == null
                    ? Collections.emptyMap()
                    : MtrReflect.asMap(MtrReflect.get(routeIdMapField, MtrReflect.get(dataCacheField, railwayData)));

            for (Object siding : collection(sidingsField, railwayData)) {
                for (Object train : MtrReflect.asCollection(MtrReflect.get(trainsField, siding))) {
                    for (Object uuidObject : MtrReflect.asCollection(MtrReflect.read(train, "ridingEntities"))) {
                        final String uuid = MtrReflect.uuidString(uuidObject);
                        if (uuid.isEmpty() || result.containsKey(uuid)) {
                            continue;
                        }
                        result.put(uuid, readRide(railwayData, train, platformToStation, routeIdMap, now, departureMemo));
                    }
                }
            }
        }
        return result;
    }

    private RideInfo readRide(Object railwayData, Object train,
                              Map<Long, Object> platformToStation, Map<?, ?> routeIdMap,
                              long now, Map<String, Long> departureMemo) {
        final RideInfo info = new RideInfo();
        info.riding = true;
        info.updatedAt = now;

        info.vehicleId = MtrReflect.idOf(train);
        info.sidingId = MtrReflect.readLong(train, 0L, "sidingId");
        info.trainType = MtrReflect.readString(train, "", "baseTrainType", "trainId");
        info.trainCars = MtrReflect.readInt(train, 0, "trainCars");
        info.speed = MtrReflect.readDouble(train, 0, "speed");
        info.manual = MtrReflect.readBoolean(train, false, "isCurrentlyManual");
        info.onRoute = MtrReflect.readBoolean(train, false, "isOnRoute");
        info.railProgress = MtrReflect.readDouble(train, 0, "railProgress");
        info.doorsOpen = MtrReflect.readDouble(train, 0, "doorValue") > 0.5;

        final long routeId = MtrReflect.readLong(train, 0L, "routeId");
        info.routeId = routeId;
        final Object route = routeIdMap.get(routeId);
        if (route != null) {
            info.routeName = MtrReflect.nameOf(route);
            info.routeColorHex = RouteRef.toHex(MtrReflect.readInt(route, 0, "color"));
            info.routeNumber = MtrReflect.readString(route, "", "lightRailRouteNumber");
            info.routeType = MtrReflect.enumName(MtrReflect.read(route, "routeType"));
            info.destination = terminusOf(route, platformToStation);
        }

        readStops(info, train, platformToStation);
        info.setDeparture(departureFor(railwayData, info.platformId, routeId, now, departureMemo), now);
        return info;
    }

    /** 用 {@link PathLayout} 定位上一站 / 本站 / 下一站，再映射成车站对象。 */
    private void readStops(RideInfo info, Object train, Map<Long, Object> platformToStation) {
        final List<?> path = new ArrayList<>(MtrReflect.asCollection(MtrReflect.read(train, "path")));
        final List<?> distances = new ArrayList<>(MtrReflect.asCollection(MtrReflect.read(train, "distances")));
        final PathLayout.StopPosition stop = PathLayout.locate(
                path, distances, info.railProgress, platformToStation.keySet(), STOP_TOLERANCE);

        if (stop.currentPlatformId != 0) {
            info.platformId = stop.currentPlatformId;
            applyStation(info, platformToStation.get(stop.currentPlatformId), false);
            info.atStation = info.speed < 0.05 && stop.distancePastStation <= STOP_TOLERANCE;
        }
        if (stop.previousPlatformId != 0) {
            final Object station = platformToStation.get(stop.previousPlatformId);
            if (station != null) {
                info.previousStationId = MtrReflect.idOf(station);
                info.previousStationName = MtrReflect.nameOf(station);
            }
        }
        if (stop.nextPlatformId != 0) {
            info.nextPlatformId = stop.nextPlatformId;
            applyStation(info, platformToStation.get(stop.nextPlatformId), true);
        }
    }

    /** 把车站对象写进 {@link RideInfo} 的本站或下一站字段。 */
    private void applyStation(RideInfo info, Object station, boolean next) {
        if (station == null) {
            return;
        }
        if (next) {
            info.nextStationId = MtrReflect.idOf(station);
            info.nextStationName = MtrReflect.nameOf(station);
        } else {
            info.stationId = MtrReflect.idOf(station);
            info.stationName = MtrReflect.nameOf(station);
        }
    }

    /** 目的地：优先取线路末端停站的自定义目的地，否则退回末端车站名。 */
    private String terminusOf(Object route, Map<Long, Object> platformToStation) {
        final List<Object> routePlatforms = new ArrayList<>(MtrReflect.asCollection(MtrReflect.read(route, "platformIds")));
        for (int i = routePlatforms.size() - 1; i >= 0; i--) {
            final String custom = MtrReflect.readString(routePlatforms.get(i), "", "customDestination");
            if (!custom.isEmpty()) {
                return custom;
            }
        }
        for (int i = routePlatforms.size() - 1; i >= 0; i--) {
            final Object station = platformToStation.get(MtrReflect.readLong(routePlatforms.get(i), 0L, "platformId", "id"));
            if (station != null) {
                return MtrReflect.nameOf(station);
            }
        }
        return "";
    }

    /** 该站台、该线路的下一班到/发时刻，来自 MTR 每 tick 维护的 {@code schedulesForPlatform}。 */
    private long departureFor(Object railwayData, long platformId, long routeId, long now, Map<String, Long> memo) {
        if (platformId == 0 || getSchedulesAtPlatform == null) {
            return 0L;
        }
        final String key = platformId + "|" + routeId;
        final Long cached = memo.get(key);
        if (cached != null) {
            return cached;
        }
        long best = 0L;
        try {
            for (Object entry : MtrReflect.asCollection(invokeOnRailway(railwayData, getSchedulesAtPlatform, platformId))) {
                final long entryRouteId = MtrReflect.readLong(entry, 0L, "routeId");
                if (routeId != 0 && entryRouteId != routeId) {
                    continue;
                }
                final long arrivalMillis = MtrReflect.readLong(entry, 0L, "arrivalMillis", "arrivalTime");
                if (arrivalMillis == 0 || arrivalMillis < now - 30_000L) {
                    continue;
                }
                if (best == 0 || arrivalMillis < best) {
                    best = arrivalMillis;
                }
            }
        } catch (RuntimeException ignored) {
            // 发车表读失败只影响发车时间，不影响乘车状态本身
        }
        memo.put(key, best);
        return best;
    }

    private Collection<?> collection(Field field, Object railwayData) {
        if (field == null) {
            return Collections.emptyList();
        }
        return MtrReflect.asCollection(MtrReflect.get(field, host(railwayData, field.getDeclaringClass())));
    }

    private BlockPos asBlockPos(Object value) {
        return value instanceof BlockPos blockPos ? blockPos : null;
    }

    private int cornerValue(Object tuple, boolean first) {
        if (tuple == null) {
            return 0;
        }
        final Method method = MtrReflect.findMethod(tuple.getClass(), first ? "getA" : "getB");
        final Object value = MtrReflect.invoke(method, tuple);
        return value instanceof Number number ? number.intValue() : 0;
    }
}
