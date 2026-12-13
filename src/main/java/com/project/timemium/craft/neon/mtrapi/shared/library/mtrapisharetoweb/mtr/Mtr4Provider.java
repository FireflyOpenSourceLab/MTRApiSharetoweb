package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlatformInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteRef;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ScheduleRow;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.StationRef;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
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
import java.util.function.Consumer;

/**
 * MTR 4.x / 5.x 数据来源（包名 {@code org.mtr.core}）。
 * <p>
 * 4.0 起 MTR 把模拟核心（Transport Simulation Core）从 Minecraft 里拆了出去，
 * 每个维度一个 {@code Simulator}，而 {@code Simulator extends Data}，
 * 所以 {@code simulator.stations / platforms / routes} 就是全部线网数据。
 * <p>
 * 关键事实（来自 Transport Simulation Core 源码）：
 * <ul>
 *   <li>{@code org.mtr.mod.Init} 持有私有的 {@code static Main main}</li>
 *   <li>{@code org.mtr.core.Main} 持有私有的 {@code ObjectImmutableList<Simulator> simulators}</li>
 *   <li>{@code Station.connectedStations}（区域重叠）就是换乘关系</li>
 *   <li>{@code Platform.area} 指回所属车站，{@code Platform.routes} 是站台经停线路</li>
 *   <li>{@code Route.getRoutePlatforms()} 给有序站台序列（含自定义目的地）</li>
 *   <li>到站：{@code Siding.getArrivals(now, platform, max, list)}，MTR 自己的 ArrivalsRequest 也走这条路径</li>
 * </ul>
 * core 的模拟线程与服务器线程不同，但 MTR 自己的 Jetty Servlet 也是跨线程读这些集合的，
 * 所以这里保持一致；读到一半结构变化会抛 ConcurrentModificationException，由上层捕获并回退到缓存。
 */
public final class Mtr4Provider implements MtrProvider {

    private static final String[] INIT_CLASSES = {"org.mtr.mod.Init", "org.mtr.init.Init"};
    private static final String[] SIMULATOR_CLASSES = {"org.mtr.core.simulation.Simulator"};
    private static final String[] SIDING_CLASSES = {"org.mtr.core.data.Siding"};
    /** 每个站台向 MTR 索取的最大班次数（对应 getArrivals 的 count 参数）。 */
    private static final int ARRIVALS_PER_PLATFORM = 16;

    private final Map<String, String> bindings = new LinkedHashMap<>();
    private String unavailableReason;

    private Field initMainField;
    private Field mainSimulatorsField;
    private Method mainGetSimulators;
    private Method initGetServerPort;
    private Method getCurrentMillis;
    private Method sidingGetArrivals;
    private Constructor<?> arrivalListConstructor;

    /** 找出 type 中第一个静态且类型为 expected 的字段。 */
    private static Field staticFieldOfType(Class<?> type, Class<?> expected) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && expected.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                } catch (RuntimeException ignored) {
                    // 忽略
                }
                return field;
            }
        }
        return null;
    }

    public Mtr4Provider() {
        try {
            init();
        } catch (Throwable throwable) {
            unavailableReason = MtrReflect.rootMessage(throwable);
        }
    }

    private void init() {
        final Class<?> initClass = MtrReflect.loadClass(INIT_CLASSES);
        final Class<?> mainClass = MtrReflect.loadClass("org.mtr.core.Main");
        final Class<?> simulatorClass = MtrReflect.loadClass(SIMULATOR_CLASSES);
        if (initClass == null || mainClass == null || simulatorClass == null) {
            throw new MtrUnavailableException("未找到 MTR 4.x 的 org.mtr.core 类");
        }
        bindings.put("init", initClass.getName());
        bindings.put("main", mainClass.getName());
        bindings.put("simulator", simulatorClass.getName());

        initMainField = MtrReflect.findField(initClass, "main", "instance", "MAIN");
        if (initMainField == null) {
            // 兜底：扫描 Init 中类型为 org.mtr.core.Main 的静态字段
            initMainField = staticFieldOfType(initClass, mainClass);
        }
        if (initMainField == null) {
            throw new MtrUnavailableException("Init.main 字段不存在，MTR 版本可能不兼容");
        }
        mainSimulatorsField = MtrReflect.findField(mainClass, "simulators");
        if (mainSimulatorsField == null) {
            mainGetSimulators = MtrReflect.findMethod(mainClass, "getSimulators");
        }
        if (mainSimulatorsField == null && mainGetSimulators == null) {
            throw new MtrUnavailableException("Main.simulators 字段不存在，MTR 版本可能不兼容");
        }

        initGetServerPort = MtrReflect.findMethod(initClass, "getServerPort");
        getCurrentMillis = MtrReflect.findMethod(simulatorClass, "getCurrentMillis");

        final Class<?> sidingClass = MtrReflect.loadClass(SIDING_CLASSES);
        sidingGetArrivals = findArrivalsMethod(sidingClass);
        if (sidingGetArrivals != null) {
            final Class<?> listClass = sidingGetArrivals.getParameterTypes()[3];
            try {
                arrivalListConstructor = listClass.getDeclaredConstructor();
                arrivalListConstructor.setAccessible(true);
            } catch (Exception ignored) {
                arrivalListConstructor = null;
            }
        }
        bindings.put("siding.getArrivals", sidingGetArrivals != null ? "ok" : "缺失（到站接口返回空）");
        bindings.put("siding.vehicles", vehicleSource(sidingClass));
        bindings.put("mtrWebServerPort", String.valueOf(serverPort()));
    }

    /** 记录从哪条途径读到了车辆列表，/api/v1/debug 里一眼能看出乘车状态为什么是空的。 */
    private String vehicleSource(Class<?> sidingClass) {
        if (sidingClass == null) {
            return "缺失（Siding 类不存在）";
        }
        if (MtrReflect.findField(sidingClass, "vehicles") != null) {
            return "ok(vehicles)";
        }
        if (MtrReflect.findField(sidingClass, "vehicleIdMap") != null) {
            return "ok(vehicleIdMap)";
        }
        if (MtrReflect.findMethod(sidingClass, "iterateVehicles", Consumer.class) != null) {
            return "ok(iterateVehicles)";
        }
        return "缺失（乘车状态不可用）";
    }

    private Method findArrivalsMethod(Class<?> sidingClass) {
        if (sidingClass == null) {
            return null;
        }
        for (Method method : sidingClass.getMethods()) {
            // getArrivals(long currentMillis, Platform platform, int maxCount, ObjectArrayList<ArrivalResponse> out)
            if (method.getName().equals("getArrivals")
                    && method.getParameterCount() >= 4
                    && method.getParameterTypes()[0] == long.class) {
                return method;
            }
        }
        return null;
    }

    private int serverPort() {
        final Object value = MtrReflect.invoke(initGetServerPort, null);
        return value instanceof Number number ? number.intValue() : -2;
    }

    @Override
    public String name() {
        return "MTR 4.x";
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

    // ------------------------------------------------------------------ 快照

    @Override
    public NetworkSnapshot snapshot() {
        final NetworkSnapshot merged = new NetworkSnapshot();
        if (!available()) {
            return merged;
        }
        final List<Object> simulators = simulators();
        if (simulators.isEmpty()) {
            bindings.put("simulators", "空（服务器尚未启动或模拟核心未初始化）");
            return merged;
        }
        bindings.put("simulators", String.valueOf(simulators.size()));
        for (Object simulator : simulators) {
            try {
                merged.merge(readSimulator(simulator));
            } catch (RuntimeException exception) {
                bindings.put("simulatorError:" + MtrReflect.readString(simulator, "?", "dimension"), MtrReflect.rootMessage(exception));
            }
        }
        merged.reindex();
        return merged;
    }

    private List<Object> simulators() {
        final Object main = MtrReflect.get(initMainField, null);
        if (main == null) {
            return Collections.emptyList();
        }
        final Object value = mainSimulatorsField != null
                ? MtrReflect.get(mainSimulatorsField, main)
                : MtrReflect.invoke(mainGetSimulators, main);
        return new ArrayList<>(MtrReflect.asCollection(value));
    }

    private NetworkSnapshot readSimulator(Object simulator) {
        final NetworkSnapshot snapshot = new NetworkSnapshot();
        final String dimension = dimensionOf(simulator);
        snapshot.dimensions.add(dimension);

        final Map<Long, StationInfo> stations = new LinkedHashMap<>();
        final Map<Long, PlatformInfo> platforms = new LinkedHashMap<>();

        // 1) 车站
        for (Object station : collection(simulator, "stations")) {
            final long id = MtrReflect.callLong(station, 0L, "getId");
            if (id == 0) {
                continue;
            }
            final StationInfo info = new StationInfo();
            info.id = id;
            info.name = MtrReflect.str(station, "", "getName");
            info.color = (int) MtrReflect.lng(station, 0L, "getColor");
            info.colorHex = RouteRef.toHex(info.color);
            info.transportMode = MtrReflect.enumName(MtrReflect.call(station, "getTransportMode"));
            info.dimension = dimension;
            info.zone = (int) MtrReflect.lng(station, 0L, "getZone1");

            info.minX = (int) MtrReflect.lng(station, 0L, "getMinX");
            info.maxX = (int) MtrReflect.lng(station, 0L, "getMaxX");
            info.minZ = (int) MtrReflect.lng(station, 0L, "getMinZ");
            info.maxZ = (int) MtrReflect.lng(station, 0L, "getMaxZ");

            final Object midPosition = MtrReflect.call(station, "getMidPosition", "getCenter");
            if (midPosition != null) {
                info.x = MtrReflect.callDouble(midPosition, (info.minX + info.maxX) / 2.0, "getX");
                info.z = MtrReflect.callDouble(midPosition, (info.minZ + info.maxZ) / 2.0, "getZ");
            } else {
                info.x = (info.minX + info.maxX) / 2.0;
                info.z = (info.minZ + info.maxZ) / 2.0;
            }

            // 出口
            for (Object exit : MtrReflect.asCollection(MtrReflect.call(station, "getExits"))) {
                final StationInfo.ExitInfo exitInfo = new StationInfo.ExitInfo();
                exitInfo.parent = MtrReflect.str(exit, "", "getName", "getExitName");
                for (Object destination : MtrReflect.asCollection(MtrReflect.call(exit, "getDestinations"))) {
                    exitInfo.destinations.add(String.valueOf(destination));
                }
                info.exits.add(exitInfo);
            }
            info.exits.sort(Comparator.comparing(exit -> exit.parent));

            stations.put(id, info);
        }

        // 2) 站台（Platform.area 指回车站）
        for (Object platform : collection(simulator, "platforms")) {
            final long id = MtrReflect.callLong(platform, 0L, "getId");
            if (id == 0) {
                continue;
            }
            final PlatformInfo info = new PlatformInfo();
            info.id = id;
            info.name = MtrReflect.str(platform, "", "getName");
            info.transportMode = MtrReflect.enumName(MtrReflect.call(platform, "getTransportMode"));
            info.dimension = dimension;
            info.dwellTime = MtrReflect.callInt(platform, 0, "getDwellTime");

            final Object midPosition = MtrReflect.call(platform, "getMidPosition");
            if (midPosition != null) {
                info.x = MtrReflect.callDouble(midPosition, 0, "getX");
                info.y = MtrReflect.callDouble(midPosition, 0, "getY");
                info.z = MtrReflect.callDouble(midPosition, 0, "getZ");
            }

            final Object area = MtrReflect.read(platform, "area");
            if (area != null) {
                info.stationId = MtrReflect.callLong(area, 0L, "getId");
                info.stationName = MtrReflect.str(area, "", "getName");
            }

            platforms.put(id, info);
            final StationInfo station = stations.get(info.stationId);
            if (station != null) {
                station.platformIds.add(id);
                // 站台经停线路 → 车站所属线路
                for (Object route : MtrReflect.asCollection(MtrReflect.read(platform, "routes"))) {
                    addRouteRef(station, route);
                }
            }
        }

        // 3) 线路（站序来自 Route.getRoutePlatforms()）
        final List<RouteInfo> routes = new ArrayList<>();
        for (Object route : collection(simulator, "routes")) {
            final long id = MtrReflect.callLong(route, 0L, "getId");
            if (id == 0) {
                continue;
            }
            final RouteInfo info = new RouteInfo();
            info.id = id;
            info.name = MtrReflect.str(route, "", "getName");
            info.color = (int) MtrReflect.lng(route, 0L, "getColor");
            info.colorHex = RouteRef.toHex(info.color);
            info.transportMode = MtrReflect.enumName(MtrReflect.call(route, "getTransportMode"));
            info.dimension = dimension;
            info.routeType = MtrReflect.enumName(MtrReflect.call(route, "getRouteType"));
            info.lightRailRouteNumber = MtrReflect.str(route, "", "getRouteNumber");
            info.lightRail = "LIGHT_RAIL".equals(info.routeType);
            info.hidden = MtrReflect.flag(route, false, "getHidden", "isHidden");
            info.circularState = MtrReflect.enumName(MtrReflect.call(route, "getCircularState"));

            final Set<Long> seenStations = new HashSet<>();
            int order = 0;
            for (Object routePlatform : MtrReflect.asCollection(MtrReflect.call(route, "getRoutePlatforms"))) {
                final Object platform = MtrReflect.read(routePlatform, "platform");
                final long platformId = platform == null ? 0 : MtrReflect.callLong(platform, 0L, "getId");
                if (platformId == 0) {
                    continue;
                }
                final String customDestination = MtrReflect.str(routePlatform, "", "getCustomDestination");
                info.platformIds.add(platformId);

                final long stationId = platform == null ? 0 : stationIdOf(platform);
                if (stationId != 0 && seenStations.add(stationId)) {
                    final PlatformInfo platformInfo = platforms.get(platformId);
                    final String stationName = platformInfo == null ? "" : platformInfo.stationName;
                    info.stations.add(new RouteInfo.StationStop(stationId, stationName, order, customDestination));
                    order++;
                }
            }
            info.stationCount = info.stations.size();
            routes.add(info);
        }

        // 4) 换乘关系（区域重叠的车站）
        for (Object station : collection(simulator, "stations")) {
            final long id = MtrReflect.callLong(station, 0L, "getId");
            final StationInfo info = stations.get(id);
            if (info == null) {
                continue;
            }
            final Set<Long> added = new LinkedHashSet<>();
            for (Object other : MtrReflect.asCollection(MtrReflect.read(station, "connectedStations"))) {
                final long otherId = MtrReflect.callLong(other, 0L, "getId");
                if (otherId == 0 || otherId == id || !added.add(otherId)) {
                    continue;
                }
                final StationInfo target = stations.get(otherId);
                info.connections.add(new StationRef(otherId, target == null ? "" : target.name));
            }
            info.connections.sort(Comparator.comparing(ref -> ref.name, String.CASE_INSENSITIVE_ORDER));
        }

        for (StationInfo station : stations.values()) {
            station.routes.sort(Comparator.comparing(ref -> ref.name, String.CASE_INSENSITIVE_ORDER));
            station.interchange = station.routes.size() >= 2;
            station.platformIds.sort(Comparator.naturalOrder());
        }

        snapshot.stations.addAll(stations.values());
        snapshot.platforms.addAll(platforms.values());
        snapshot.routes.addAll(routes);
        snapshot.reindex();
        return snapshot;
    }

    private long stationIdOf(Object platform) {
        final Object area = MtrReflect.read(platform, "area");
        return area == null ? 0 : MtrReflect.callLong(area, 0L, "getId");
    }

    private void addRouteRef(StationInfo station, Object route) {
        final long routeId = MtrReflect.callLong(route, 0L, "getId");
        if (routeId == 0 || station.routes.stream().anyMatch(ref -> ref.id == routeId)) {
            return;
        }
        final String name = MtrReflect.str(route, "", "getName");
        final int color = (int) MtrReflect.lng(route, 0L, "getColor");
        final String mode = MtrReflect.enumName(MtrReflect.call(route, "getTransportMode"));
        station.routes.add(new RouteRef(routeId, name, color, mode));
    }

    // ------------------------------------------------------------------ 到站

    @Override
    public List<ScheduleRow> schedules(String dimension, long stationId) {
        final List<ScheduleRow> rows = new ArrayList<>();
        if (!available() || sidingGetArrivals == null || arrivalListConstructor == null) {
            return rows;
        }
        final Object simulator = findSimulator(dimension);
        if (simulator == null) {
            return rows;
        }
        final Object station = MtrReflect.asMap(MtrReflect.read(simulator, "stationIdMap")).get(stationId);
        if (station == null) {
            return rows;
        }

        final long now = getCurrentMillis == null
                ? System.currentTimeMillis()
                : MtrReflect.callLong(simulator, System.currentTimeMillis(), "getCurrentMillis");

        final List<Object> buffer = new ArrayList<>();
        final Set<String> visited = new HashSet<>();
        for (Object platform : MtrReflect.asCollection(MtrReflect.read(station, "savedRails"))) {
            final long platformId = MtrReflect.callLong(platform, 0L, "getId");
            if (platformId == 0) {
                continue;
            }
            for (Object route : MtrReflect.asCollection(MtrReflect.read(platform, "routes"))) {
                for (Object depot : MtrReflect.asCollection(MtrReflect.read(route, "depots"))) {
                    for (Object siding : MtrReflect.asCollection(MtrReflect.read(depot, "savedRails"))) {
                        final long sidingId = MtrReflect.callLong(siding, 0L, "getId");
                        if (!visited.add(platformId + "_" + sidingId)) {
                            continue;
                        }
                        try {
                            final Object list = arrivalListConstructor.newInstance();
                            final Object[] args = buildArrivalArgs(sidingGetArrivals, now, platform, list);
                            MtrReflect.invoke(sidingGetArrivals, siding, args);
                            buffer.addAll(MtrReflect.asCollection(list));
                        } catch (Exception ignored) {
                            // 单个车型/侧线失败不影响其他班次
                        }
                    }
                }
            }
        }

        for (Object arrival : buffer) {
            final long arrivalMillis = MtrReflect.callLong(arrival, 0L, "getArrival");
            if (arrivalMillis == 0) {
                continue;
            }
            final ScheduleRow row = new ScheduleRow(
                    MtrReflect.callLong(arrival, 0L, "getPlatformId"),
                    MtrReflect.callLong(arrival, 0L, "getRouteId"),
                    arrivalMillis,
                    MtrReflect.callInt(arrival, 0, "getCarCount"),
                    0
            );
            row.destination = MtrReflect.callString(arrival, "", "getDestination");
            row.realtime = MtrReflect.callBoolean(arrival, false, "getRealtime");
            final long departureMillis = MtrReflect.callLong(arrival, 0L, "getDeparture");
            row.departureMillis = departureMillis > 0 ? departureMillis : arrivalMillis;
            rows.add(row);
        }
        rows.sort(Comparator.comparingLong(row -> row.arrivalMillis));
        return rows;
    }

    /**
     * 按 MTR 4 的真实签名拼参数：{@code getArrivals(long currentMillis, Platform platform, long count, ObjectArrayList out)}。
     * <p>
     * 注意第 3 个参数是 long（每站台最多返回多少班），不是 int；早期版本曾用 int，
     * 所以这里按「位置 + 实际类型」赋值，而不是按类型猜，否则会把时间戳塞进 count。
     */
    private Object[] buildArrivalArgs(Method method, long now, Object platform, Object list) {
        final Class<?>[] types = method.getParameterTypes();
        final Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            final Class<?> type = types[i];
            if (i == types.length - 1) {
                args[i] = list;
            } else if (type.isInstance(platform)) {
                args[i] = platform;
            } else if (i == 0) {
                args[i] = now;
            } else if (type == long.class || type == Long.class) {
                args[i] = (long) ARRIVALS_PER_PLATFORM;
            } else if (type == int.class || type == Integer.class) {
                args[i] = ARRIVALS_PER_PLATFORM;
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    // ------------------------------------------------------------------ 乘车状态（实时，不缓存）

    /**
     * 一次扫描所有维度、所有侧线、所有车辆，把「谁在哪列车上」整理成 UUID → {@link RideInfo}。
     * <p>
     * MTR 4 的 {@code VehicleExtraData} 已经由模拟线程预计算好 previous / this / next
     * 三段的车站与线路信息（{@code setRoutePlatformInfo}），所以本站、下一站、线路名都是现成的，
     * 这里只是把它们读出来，不额外推算。
     */
    @Override
    public Map<String, RideInfo> rides() {
        final Map<String, RideInfo> result = new LinkedHashMap<>();
        if (!available()) {
            return result;
        }
        final long now = System.currentTimeMillis();
        // 同一站台同一线路的「下一班」只查一次，多人在同站时省掉重复遍历
        final Map<String, Long> departureMemo = new HashMap<>();

        for (Object simulator : simulators()) {
            final String dimension = dimensionOf(simulator);
            for (Object siding : collection(simulator, "sidings")) {
                for (Object vehicle : vehiclesOf(siding)) {
                    final Object extra = MtrReflect.read(vehicle, "vehicleExtraData");
                    if (extra == null) {
                        continue;
                    }
                    for (Object ridingEntity : ridingEntitiesOf(extra)) {
                        final String uuid = MtrReflect.uuidString(MtrReflect.read(ridingEntity, "uuid"));
                        if (uuid.isEmpty() || result.containsKey(uuid)) {
                            continue;
                        }
                        // ridingCar >= 0 才算真正在车上；站台上待命或正在上车的实体不计入
                        if (!MtrReflect.callBoolean(ridingEntity, true, "isOnVehicle")) {
                            continue;
                        }
                        result.put(uuid, readRide(dimension, vehicle, extra, ridingEntity, now, departureMemo));
                    }
                }
            }
        }
        return result;
    }

    private RideInfo readRide(String dimension, Object vehicle, Object extra, Object ridingEntity,
                              long now, Map<String, Long> departureMemo) {
        final RideInfo info = new RideInfo();
        info.riding = true;
        info.updatedAt = now;

        info.vehicleId = MtrReflect.callLong(vehicle, 0L, "getId");
        info.sidingId = MtrReflect.lng(extra, 0L, "getSidingId");
        info.depotId = MtrReflect.lng(extra, 0L, "getDepotId");
        info.departureIndex = MtrReflect.readLong(vehicle, 0L, "departureIndex");
        info.ridingCar = MtrReflect.callInt(ridingEntity, -1, "getRidingCar");
        info.driver = MtrReflect.callBoolean(ridingEntity, false, "isDriver");
        info.trainCars = carsOf(vehicle, extra);
        info.speed = MtrReflect.readDouble(vehicle, 0, "speed");
        info.manual = MtrReflect.callBoolean(extra, false, "getIsCurrentlyManual");
        info.onRoute = MtrReflect.callBoolean(vehicle, false, "getIsOnRoute");
        info.railProgress = MtrReflect.readDouble(vehicle, 0, "railProgress");
        info.doorsOpen = MtrReflect.flag(extra, false, "doorTarget")
                || MtrReflect.callInt(extra, 0, "getDoorMultiplier") > 0;

        // 线路（MTR 已按当前停站区间算好 this/previous/next 三段）
        info.routeId = MtrReflect.lng(extra, 0L, "getThisRouteId");
        info.routeName = MtrReflect.str(extra, "", "getThisRouteName");
        info.routeColorHex = RouteRef.toHex((int) MtrReflect.lng(extra, 0L, "getThisRouteColor"));
        info.routeNumber = MtrReflect.str(extra, "", "getThisRouteNumber");
        info.routeType = MtrReflect.enumName(MtrReflect.call(extra, "getThisRouteType"));
        info.destination = MtrReflect.str(extra, "", "getThisRouteDestination");

        // 本站 / 上一站 / 下一站
        info.stationId = MtrReflect.lng(extra, 0L, "getThisStationId");
        info.stationName = MtrReflect.str(extra, "", "getThisStationName");
        info.platformId = MtrReflect.lng(extra, 0L, "getThisPlatformId");

        info.previousStationId = MtrReflect.lng(extra, 0L, "getPreviousStationId");
        info.previousStationName = MtrReflect.str(extra, "", "getPreviousStationName");

        info.nextStationId = MtrReflect.lng(extra, 0L, "getNextStationId");
        info.nextStationName = MtrReflect.str(extra, "", "getNextStationName");
        info.nextPlatformId = MtrReflect.lng(extra, 0L, "getNextPlatformId");
        info.nextDestination = MtrReflect.str(extra, "", "getNextRouteDestination");
        info.terminating = MtrReflect.flag(extra, false, "getIsTerminating");

        info.atStation = info.doorsOpen || (info.stationId != 0 && info.speed < 0.05);

        info.setDeparture(
                departureFor(dimension, info.stationId, info.platformId, info.routeId, now, departureMemo),
                now);
        return info;
    }

    private int carsOf(Object vehicle, Object extra) {
        int cars = MtrReflect.asCollection(MtrReflect.read(extra, "immutableVehicleCars")).size();
        if (cars == 0) {
            cars = MtrReflect.asCollection(MtrReflect.call(vehicle, "getVehicleCars")).size();
        }
        return cars;
    }

    /**
     * 枚举一条侧线上的车辆。不同版本命名不一样：
     * 4.0.x 是私有的 {@code vehicles}（ObjectArraySet），master/5.x 是 {@code vehicleIdMap}
     * 或公开的 {@code iterateVehicles}。三处都试，避免换个小版本就整块失效。
     */
    private Collection<?> vehiclesOf(Object siding) {
        final Object vehicles = MtrReflect.read(siding, "vehicles");
        if (vehicles instanceof Map<?, ?> map) {
            return map.values();
        }
        if (vehicles instanceof Collection<?> collection) {
            return collection;
        }
        final Object idMap = MtrReflect.read(siding, "vehicleIdMap");
        if (idMap instanceof Map<?, ?> map) {
            return map.values();
        }
        final List<Object> list = new ArrayList<>();
        final Method iterate = MtrReflect.findMethod(siding.getClass(), "iterateVehicles", Consumer.class);
        if (iterate != null) {
            MtrReflect.invoke(iterate, siding, (Consumer<Object>) list::add);
        }
        return list;
    }

    private Collection<?> ridingEntitiesOf(Object extra) {
        final Object value = MtrReflect.read(extra, "ridingEntities");
        if (value != null) {
            return MtrReflect.asCollection(value);
        }
        final List<Object> entities = new ArrayList<>();
        final Method iterate = MtrReflect.findMethod(extra.getClass(), "iterateRidingEntities", Consumer.class);
        if (iterate != null) {
            MtrReflect.invoke(iterate, extra, (Consumer<Object>) entities::add);
        }
        return entities;
    }

    /**
     * 当前站台、当前线路的下一班发车时刻。走的是与 /arrivals 相同的 {@code Siding.getArrivals}，
     * 所以拿到的是 MTR 的实时推算值（含延误修正），不是静态时刻表。
     */
    private long departureFor(String dimension, long stationId, long platformId, long routeId,
                              long now, Map<String, Long> memo) {
        if (stationId == 0 || routeId == 0) {
            return 0L;
        }
        final String key = stationId + "|" + platformId + "|" + routeId;
        final Long cached = memo.get(key);
        if (cached != null) {
            return cached;
        }
        long best = 0L;
        try {
            for (ScheduleRow row : schedules(dimension, stationId)) {
                if (row.routeId != routeId) {
                    continue;
                }
                if (platformId != 0 && row.platformId != platformId) {
                    continue;
                }
                final long time = row.departureMillis > 0 ? row.departureMillis : row.arrivalMillis;
                if (time == 0 || time < now - 30_000L) {
                    continue;
                }
                if (best == 0 || time < best) {
                    best = time;
                }
            }
        } catch (RuntimeException ignored) {
            // 发车表读失败只影响发车时间，不影响乘车状态本身
        }
        memo.put(key, best);
        return best;
    }

    /**
     * MTR 4 core 用 {@code minecraft/overworld} 作为维度标识，而 Minecraft/原版和 MTR 3.x
     * 用的是 {@code minecraft:overworld}。对外统一成后者，避免前端按版本拼不同格式。
     */
    private String dimensionOf(Object simulator) {
        final String dimension = MtrReflect.readString(simulator, "", "dimension");
        if (dimension.isEmpty()) {
            return "minecraft:overworld";
        }
        return dimension.replace('/', ':');
    }

    private Object findSimulator(String dimension) {
        final List<Object> simulators = simulators();
        if (simulators.isEmpty()) {
            return null;
        }
        final String normalized = dimension.replace('/', ':');
        for (Object simulator : simulators) {
            if (dimensionOf(simulator).equals(normalized)) {
                return simulator;
            }
        }
        return simulators.get(0);
    }

    private Collection<?> collection(Object target, String fieldName) {
        return MtrReflect.asCollection(MtrReflect.read(target, fieldName));
    }
}
