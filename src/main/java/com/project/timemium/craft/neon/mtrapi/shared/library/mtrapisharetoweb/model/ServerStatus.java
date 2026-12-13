package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * /api/v1/health 的返回体，用来快速判断数据链路是否打通。
 */
public class ServerStatus {
    public boolean ok = true;
    public String modVersion = "dev";
    public String mtrVersion = "";
    public boolean mtrAvailable;
    /** 实际使用的数据来源实现，如 "MTR 3.x" / "MTR 4.x"。 */
    public String provider = "";
    /** MTR 数据桥接的说明（可用时为已绑定方法清单，不可用时为失败原因）。 */
    public String bridgeDetail = "";
    public String minecraftVersion = "";
    public String serverVersion = "";
    public int playerCount;
    public int maxPlayers;
    public int stationCount;
    public int routeCount;
    public int platformCount;
    public long uptimeSeconds;
    public long serverTime;
}
