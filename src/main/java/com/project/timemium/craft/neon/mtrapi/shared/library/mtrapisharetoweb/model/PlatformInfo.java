package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 站台信息，对应 MTR 的 Platform（SavedRailBase 子类）。
 */
public class PlatformInfo {
    public long id;
    /** MTR 里站台名通常是站台编号，如 "1"。 */
    public String name = "";
    public long stationId;
    public String stationName = "";
    public String transportMode = "UNKNOWN";
    public String dimension = "";

    public double x;
    public double y;
    public double z;

    /** 停站时间（刻）。 */
    public int dwellTime;
}
