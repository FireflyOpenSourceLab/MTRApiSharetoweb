package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.NetworkSnapshot;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.RideInfo;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model.ScheduleRow;

import java.util.List;
import java.util.Map;

/**
 * MTR 数据来源的统一抽象。MTR 3.x 与 4.x 的内部结构完全不同：
 * <ul>
 *   <li>3.x：{@code mtr.data.RailwayData}，按维度（World）区分，数据在 Minecraft 侧</li>
 *   <li>4.x：{@code org.mtr.core.simulation.Simulator}，模拟核心独立于 Minecraft，数据在 core 里</li>
 * </ul>
 * 由 {@link MtrProviders} 在运行时探测选择实现，上层（Service / API）不感知版本差异。
 */
public interface MtrProvider {

    /** 人类可读的版本标识，出现在 /api/v1/health 里。 */
    String name();

    boolean available();

    String unavailableReason();

    /** 反射绑定情况，用于 /api/v1/debug 排查。 */
    Map<String, String> bindings();

    /** 完整线网快照（所有维度合并）。必须在服务端主线程调用。 */
    NetworkSnapshot snapshot();

    /**
     * 读取某车站在指定维度下的班次。
     *
     * @param dimension 维度标识，如 {@code minecraft/overworld}
     * @param stationId 车站 ID
     */
    List<ScheduleRow> schedules(String dimension, long stationId);

    /**
     * 实时读取所有正在乘车（在列车上）的玩家，键为玩家 UUID 字符串。
     * <p>
     * 与 {@link #snapshot()} 不同，这里<b>不允许缓存</b>：上/下车、所在线路、本站与下一站
     * 都必须在每个请求里现读，否则前端看到的就是过期位置。一次调用扫完所有维度，
     * 避免按玩家逐个扫描造成 O(玩家数 × 列车数)。
     * <p>
     * 必须在服务端主线程调用。
     */
    Map<String, RideInfo> rides();
}
