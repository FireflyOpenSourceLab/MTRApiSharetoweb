package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 服务器在线玩家信息。
 */
public class PlayerInfo {
    public String uuid = "";
    public String name = "";
    public String displayName = "";
    public String dimension = "";

    public double x;
    public double y;
    public double z;
    public float yaw;
    public float pitch;

    public int ping;
    public String gameMode = "SURVIVAL";
    public boolean operator;
    public float health;

    /**
     * 实时乘车状态。始终存在（不在车上时 {@code riding=false}），
     * 这样前端不用判断 null。每次请求都会重新读取 MTR 的内存数据。
     */
    public RideInfo ride = new RideInfo();
}
