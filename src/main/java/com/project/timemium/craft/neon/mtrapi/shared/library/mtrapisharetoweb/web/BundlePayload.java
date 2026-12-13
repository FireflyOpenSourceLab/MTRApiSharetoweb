package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ArrivalInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlayerInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RouteInfo;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 聚合帧的组装逻辑。刻意做成不依赖 Minecraft / MTR 的纯函数，
 * 这样帧结构、字段顺序和体积可以脱离游戏单独验证。
 */
public final class BundlePayload {

    private BundlePayload() {
    }

    /**
     * @param routes   已经过滤过隐藏线路的线路列表
     * @param arrivals 车站 ID → 到站列表
     * @param status   运行时状态（provider、版本、在线人数上限等）
     */
    public static Map<String, Object> build(NetworkSnapshot snapshot,
                                            List<RouteInfo> routes,
                                            List<PlayerInfo> players,
                                            Map<String, List<ArrivalInfo>> arrivals,
                                            Map<String, Object> status,
                                            int intervalMillis) {
        int ridingPlayers = 0;
        for (PlayerInfo player : players) {
            if (player.ride != null && player.ride.riding) {
                ridingPlayers++;
            }
        }

        final Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("routes", routes.size());
        counts.put("stations", snapshot.stations.size());
        counts.put("platforms", snapshot.platforms.size());
        counts.put("players", players.size());
        counts.put("ridingPlayers", ridingPlayers);
        counts.put("stationsWithArrivals", arrivals.size());

        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generatedAt", snapshot.generatedAt);
        payload.put("refreshIntervalMillis", intervalMillis);
        payload.put("realtime", false);
        payload.put("status", status);
        payload.put("dimensions", snapshot.dimensions);
        payload.put("counts", counts);
        payload.put("routes", routes);
        payload.put("stations", snapshot.stations);
        payload.put("platforms", snapshot.platforms);
        payload.put("arrivals", arrivals);
        payload.put("players", players);
        return payload;
    }
}
