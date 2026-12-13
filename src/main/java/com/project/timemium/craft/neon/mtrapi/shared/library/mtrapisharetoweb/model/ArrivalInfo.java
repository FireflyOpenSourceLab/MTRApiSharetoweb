package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 到站（发车）信息，来自 MTR 的 {@code ScheduleEntry}。
 */
public class ArrivalInfo {
    public long stationId;
    public String stationName = "";
    public long platformId;
    public String platformName = "";

    public long routeId;
    public String routeName = "";
    public String routeColorHex = "#000000";

    /** 目的地（优先使用 MTR 的自定义目的地，其次用线路终点站）。 */
    public String destination = "";
    public String transportMode = "UNKNOWN";
    public String dimension = "";

    /** 计划到站时间（Unix 毫秒）。 */
    public long arrivalTime;
    public String arrivalTimeIso = "";
    /** 距到站还有多少秒，已到站/已过期时可能为负数。 */
    public long secondsUntil;
    public double minutesUntil;

    public int trainCars;
    /** 该班次在站序中的位置。 */
    public int currentStationIndex;
    /** 是否为实时班次（MTR 4.x 提供）。 */
    public boolean realtime;
}
