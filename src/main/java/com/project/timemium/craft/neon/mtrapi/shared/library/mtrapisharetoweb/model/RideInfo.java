package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 玩家乘车状态（实时）。
 * <p>
 * 这份数据<b>不做任何缓存</b>：每次请求都现读 MTR 的内存对象。
 * <ul>
 *   <li>MTR 3.x：{@code RailwayData.sidings → Siding.trains → TrainServer}，
 *       乘客列表来自 {@code Train.ridingEntities}（玩家 UUID 集合）</li>
 *   <li>MTR 4.x：{@code Data.sidings → Vehicle.vehicleExtraData.ridingEntities}，
 *       其中 {@code VehicleRidingEntity.isOnVehicle()} 为 true 才算真正在车上</li>
 * </ul>
 * 因此「上/下车」体现为 {@link #riding} 的翻转，以及 {@link #vehicleId} 的变化。
 */
public class RideInfo {

    /** 是否在列车上。false 时其余字段均为 0 / 空串，方便前端统一处理。 */
    public boolean riding;

    /** 列车编号（MTR 4 为 Vehicle id，MTR 3 为 TrainServer id）。 */
    public long vehicleId;
    /** 侧线 ID（列车所属）。 */
    public long sidingId;
    /** 车辆段 ID（MTR 4 才有，3.x 恒为 0）。 */
    public long depotId;
    /**
     * MTR 4 的班次序号（{@code Vehicle.departureIndex}）。同一列车整趟不变，
     * 因此「(sidingId, departureIndex)」可当作一次运行的稳定标识；3.x 恒为 0。
     */
    public long departureIndex;
    /** 玩家所在车厢序号（从 0 开始），未知为 -1。 */
    public int ridingCar = -1;
    /** 玩家是否坐在驾驶位。 */
    public boolean driver;
    /** 车型标识（MTR 3 的 baseTrainType；4.x 未暴露时为默认车型名）。 */
    public String trainType = "";
    /** 编组辆数。 */
    public int trainCars;
    /** 当前速度（格/秒量级，与 MTR 内部一致）。 */
    public double speed;
    /** 车门是否开启（停站上客时为 true）。 */
    public boolean doorsOpen;
    /** 是否手动驾驶。 */
    public boolean manual;
    /** 是否在运营线路上（false 表示在车辆段/回库途中）。 */
    public boolean onRoute;
    /** 是否正停靠在本站站台。 */
    public boolean atStation;
    /** 沿线路的里程进度（米）。 */
    public double railProgress;

    // ---------------------------------------------------------------- 线路

    public long routeId;
    public String routeName = "";
    public String routeColorHex = "";
    /** 轻轨/特殊线路编号。 */
    public String routeNumber = "";
    public String routeType = "NORMAL";
    /** 本次列车开往的方向（终点站或自定义目的地）。 */
    public String destination = "";

    // ---------------------------------------------------------------- 本站

    public long stationId;
    public String stationName = "";
    public long platformId;

    /** 上一站（刚驶离的车站）。 */
    public long previousStationId;
    public String previousStationName = "";

    // ---------------------------------------------------------------- 下一站

    public long nextStationId;
    public String nextStationName = "";
    public long nextPlatformId;
    /** 下一段行程的目的地（换乘/贯通运营时可能与当前线路不同）。 */
    public String nextDestination = "";
    /** 本班次是否即将终到（下一站为终点）。 */
    public boolean terminating;

    // ---------------------------------------------------------------- 发车

    /** 当前站台、当前线路的下一班发车时刻（Unix 毫秒）。取不到时为 0。 */
    public long departureTime;
    public String departureTimeIso = "";
    /** 距离发车还有多少秒。 */
    public long departureSeconds;

    /** 本次读取的时间戳，用于判断数据新鲜度（每次请求都会变）。 */
    public long updatedAt;

    /** 写入发车时刻，并同步 ISO 字符串与倒计时。传 0 表示取不到。 */
    public void setDeparture(long millis, long now) {
        departureTime = Math.max(0, millis);
        if (departureTime == 0) {
            departureTimeIso = "";
            departureSeconds = 0;
            return;
        }
        departureTimeIso = java.time.Instant.ofEpochMilli(departureTime).toString();
        departureSeconds = Math.max(0, (departureTime - now) / 1000L);
    }
}
