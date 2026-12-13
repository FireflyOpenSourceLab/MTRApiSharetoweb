package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 线路信息。stations 为按运行方向排好序、去重后的站序。
 */
public class RouteInfo {
    public long id;
    public String name = "";
    public int color;
    public String colorHex = "#000000";
    public String transportMode = "UNKNOWN";
    public String dimension = "";

    /** MTR 的线路类型，如 NORMAL / LIGHT_RAIL / HIGH_SPEED。 */
    public String routeType = "NORMAL";
    public boolean lightRail;
    public String lightRailRouteNumber = "";
    public boolean hidden;
    /** 环线状态：NONE / CLOCKWISE / ANTICLOCKWISE。 */
    public String circularState = "NONE";

    /** 站台 ID 顺序表，保留 MTR 原始数据（含重复站台）。 */
    public List<Long> platformIds = new ArrayList<>();
    /** 车站顺序表（去重）。 */
    public List<StationStop> stations = new ArrayList<>();
    public int stationCount;

    public static class StationStop {
        public long stationId;
        public String stationName = "";
        /** 该站在站序中的位置（从 0 开始）。 */
        public int index;
        /** MTR 的自定义目的地文本，未设置时为空串。 */
        public String customDestination = "";

        public StationStop() {
        }

        public StationStop(long stationId, String stationName, int index, String customDestination) {
            this.stationId = stationId;
            this.stationName = stationName;
            this.index = index;
            this.customDestination = customDestination == null ? "" : customDestination;
        }
    }
}
