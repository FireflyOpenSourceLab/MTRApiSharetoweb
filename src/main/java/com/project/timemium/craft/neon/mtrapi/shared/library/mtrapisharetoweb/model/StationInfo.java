package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 车站信息。包含坐标范围、所属线路、是否为换乘站，以及可换乘（区域重叠）的车站。
 */
public class StationInfo {
    public long id;
    public String name = "";
    public int color;
    public String colorHex = "#000000";
    public String transportMode = "UNKNOWN";
    public String dimension = "";
    public int zone;

    /** 车站中心点（MTR 只记录 X/Z，Y 固定按 0 处理）。 */
    public double x;
    public double z;

    /** 车站覆盖范围（MTR 用两个对角点表示，Y 轴不参与）。 */
    public int minX;
    public int minZ;
    public int maxX;
    public int maxZ;

    /** 该站包含的站台 ID，按 MTR 内部顺序。 */
    public List<Long> platformIds = new ArrayList<>();
    /** 经过该站的线路，去重后按线路 ID 排序。 */
    public List<RouteRef> routes = new ArrayList<>();
    /** 是否为换乘站：经过的线路数量 >= 2。 */
    public boolean interchange;
    /** 与该站区域重叠、可以步行换乘的其他车站。 */
    public List<StationRef> connections = new ArrayList<>();
    /** 出口信息，parent 为出口编号（如 "A1"），destinations 为出口指向的地点。 */
    public List<ExitInfo> exits = new ArrayList<>();

    public static class ExitInfo {
        public String parent = "";
        public List<String> destinations = new ArrayList<>();
    }
}
