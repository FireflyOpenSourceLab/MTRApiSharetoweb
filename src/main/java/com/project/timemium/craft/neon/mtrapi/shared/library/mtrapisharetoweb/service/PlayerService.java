package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.service;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.PlayerInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 在线玩家列表。所有字段都在服务端主线程读取，避免并发修改 ConcurrentModificationException。
 * <p>
 * 类名与成员均为 Yarn 映射（项目使用 {@code yarn_mappings}）：
 * {@code ServerPlayerEntity} / {@code server.getPlayerManager()} / {@code player.getWorld()}。
 * <p>
 * 乘车状态（在不在车上、哪条线路、本站/下一站/发车时间）来自 {@link MtrDataService#rides()}，
 * 那份数据每次请求现读、不做缓存，所以玩家一下车，下一次请求就会立刻变成 {@code riding=false}。
 */
public class PlayerService {

    private final ServerThreadExecutor executor;
    private final MtrDataService data;
    private final boolean includeCoordinates;

    public PlayerService(ServerThreadExecutor executor, MtrDataService data, boolean includeCoordinates) {
        this.executor = executor;
        this.data = data;
        this.includeCoordinates = includeCoordinates;
    }

    public List<PlayerInfo> list() {
        return list(true);
    }

    /**
     * @param includeRide 是否附带实时乘车状态。玩家多、列车多时可以传 false 只取基础信息
     *                    （此时响应里不含 {@code ride} 字段）。
     */
    public List<PlayerInfo> list(boolean includeRide) {
        final Map<String, RideInfo> rides = includeRide ? data.rides() : null;
        return executor.run(server -> {
            final List<PlayerInfo> players = new ArrayList<>();
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                players.add(read(player, rides));
            }
            players.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name));
            return players;
        });
    }

    /**
     * 按 UUID 或玩家名查单个玩家，找不到返回 {@code null}。
     * 名称匹配不区分大小写，先精确再前缀包含，方便前端直接用玩家名查询。
     */
    public PlayerInfo find(String key, boolean includeRide) {
        if (key == null || key.trim().isEmpty()) {
            return null;
        }
        final String target = key.trim();
        final Map<String, RideInfo> rides = includeRide ? data.rides() : null;
        return executor.run(server -> {
            ServerPlayerEntity exact = null;
            ServerPlayerEntity fuzzy = null;
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                final String name = player.getGameProfile().getName();
                if (player.getUuid().toString().equalsIgnoreCase(target)
                        || name.equalsIgnoreCase(target)) {
                    exact = player;
                    break;
                }
                if (fuzzy == null && name.toLowerCase(Locale.ROOT).contains(target.toLowerCase(Locale.ROOT))) {
                    fuzzy = player;
                }
            }
            final ServerPlayerEntity found = exact != null ? exact : fuzzy;
            return found == null ? null : read(found, rides);
        });
    }

    private PlayerInfo read(ServerPlayerEntity player, Map<String, RideInfo> rides) {
        final PlayerInfo info = new PlayerInfo();
        info.uuid = player.getUuid().toString();
        info.name = player.getGameProfile().getName();
        info.displayName = player.getDisplayName().getString();
        info.dimension = player.getWorld().getRegistryKey().getValue().toString();

        if (includeCoordinates) {
            info.x = player.getX();
            info.y = player.getY();
            info.z = player.getZ();
            info.yaw = player.getYaw();
            info.pitch = player.getPitch();
        }

        info.ping = player.pingMilliseconds;
        info.gameMode = player.interactionManager.getGameMode().getName();
        info.operator = player.hasPermissionLevel(2);
        info.health = player.getHealth();

        if (rides != null) {
            final RideInfo ride = rides.get(info.uuid);
            // 在车上用读到的实时状态，不在车上给一个 riding=false 的空对象，前端无需判空
            info.ride = ride != null ? ride : new RideInfo();
        }
        return info;
    }

    public int maxPlayers() {
        return executor.run(server -> server.getPlayerManager().getMaxPlayerCount());
    }
}
