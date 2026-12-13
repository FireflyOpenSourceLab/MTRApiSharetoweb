package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 从 MTR 读到的原始班次行，由服务层补充线路名、目的地等信息。
 */
public class ScheduleRow {
    public long platformId;
    public long routeId;
    /** 计划到站时间（Unix 毫秒）。MTR 3.x 来自 ScheduleEntry.arrivalMillis，4.x 来自 ArrivalResponse.getArrival()。 */
    public long arrivalMillis;
    /**
     * 计划发车时间（Unix 毫秒）。MTR 4.x 由 {@code ArrivalResponse.getDeparture()} 提供；
     * MTR 3.x 只有到站时刻，故与 {@link #arrivalMillis} 相同。
     */
    public long departureMillis;
    public int trainCars;
    public int currentStationIndex;
    /** MTR 4.x 会直接给出目的地，3.x 留空由服务层推导。 */
    public String destination = "";
    /** 是否为实时（非时刻表推算）班次。 */
    public boolean realtime;

    public ScheduleRow() {
    }

    public ScheduleRow(long platformId, long routeId, long arrivalMillis, int trainCars, int currentStationIndex) {
        this.platformId = platformId;
        this.routeId = routeId;
        this.arrivalMillis = arrivalMillis;
        this.trainCars = trainCars;
        this.currentStationIndex = currentStationIndex;
    }
}
