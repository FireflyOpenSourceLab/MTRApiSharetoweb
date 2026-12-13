package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 线路的轻量引用，用于挂在车站的换乘信息里。
 */
public class RouteRef {
    public long id;
    public String name = "";
    public int color;
    public String colorHex = "#000000";
    public String transportMode = "UNKNOWN";

    public RouteRef() {
    }

    public RouteRef(long id, String name, int color, String transportMode) {
        this.id = id;
        this.name = name;
        this.color = color;
        this.colorHex = toHex(color);
        this.transportMode = transportMode;
    }

    /** 把 MTR 的 RGB 整数转成 #RRGGBB，方便前端直接使用。 */
    public static String toHex(int color) {
        return String.format("#%06X", color & 0xFFFFFF);
    }
}
