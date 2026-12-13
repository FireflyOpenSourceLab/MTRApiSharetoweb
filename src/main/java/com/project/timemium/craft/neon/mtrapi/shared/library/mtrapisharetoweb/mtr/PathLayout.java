package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 把 MTR 列车的「路径 + 累计里程 + 当前里程」换算成上一站 / 本站 / 下一站。
 * <p>
 * MTR 3.x 的 {@code TrainServer} 只给出 {@code path}（每个 PathData 含 {@code savedRailBaseId}
 * 与 {@code dwellTime}）、{@code distances}（累计里程）和 {@code railProgress}，
 * 没有现成的「当前停靠站」字段，所以这里按里程自己定位。
 * <p>
 * 只通过反射读取这两个字段，不依赖具体 MTR 版本，也不接触服务器状态，
 * 因此可以脱离游戏单独验证（见 {@code src/test} 下的 PathLayoutTest）。
 */
public final class PathLayout {

    private PathLayout() {
    }

    /**
     * @param path               MTR 的 {@code Train.path}（PathData 列表）
     * @param distances          与 path 等长的累计里程列表
     * @param railProgress       列车当前里程
     * @param knownPlatformIds   已知站台 ID（用来排除车辆段侧线等非站台停站段）
     * @param tolerance          判定「已到达」的里程容差
     */
    public static StopPosition locate(List<?> path, List<?> distances, double railProgress,
                                      Collection<Long> knownPlatformIds, double tolerance) {
        final StopPosition position = new StopPosition();
        if (path == null || path.isEmpty() || knownPlatformIds == null) {
            return position;
        }

        final List<Long> platforms = new ArrayList<>();
        final List<Double> stopDistances = new ArrayList<>();
        double lastDistance = 0;
        for (int i = 0; i < path.size(); i++) {
            final Object pathData = path.get(i);
            if (pathData == null || MtrReflect.readInt(pathData, 0, "dwellTime") <= 0) {
                continue;
            }
            final long platformId = MtrReflect.readLong(pathData, 0L, "savedRailBaseId");
            if (platformId == 0 || !knownPlatformIds.contains(platformId)) {
                continue;
            }
            lastDistance = distances != null && i < distances.size()
                    ? MtrReflect.toDouble(distances.get(i), lastDistance)
                    : lastDistance;
            platforms.add(platformId);
            stopDistances.add(lastDistance);
        }
        if (platforms.isEmpty()) {
            return position;
        }

        // 最后一个「已到达」的停站段就是本站
        int current = -1;
        for (int i = 0; i < stopDistances.size(); i++) {
            if (stopDistances.get(i) <= railProgress + tolerance) {
                current = i;
            } else {
                break;
            }
        }

        if (current < 0) {
            // 刚出车辆段，还没到第一站
            position.nextPlatformId = platforms.get(0);
            return position;
        }

        position.currentPlatformId = platforms.get(current);
        position.currentDistance = stopDistances.get(current);
        position.distancePastStation = Math.max(0, railProgress - position.currentDistance);
        if (current > 0) {
            position.previousPlatformId = platforms.get(current - 1);
        }
        if (current + 1 < platforms.size()) {
            position.nextPlatformId = platforms.get(current + 1);
        }
        return position;
    }

    /** 定位结果。ID 为 0 表示该位置不存在（例如刚发车时没有「上一站」）。 */
    public static final class StopPosition {
        public long previousPlatformId;
        public long currentPlatformId;
        public long nextPlatformId;
        /** 本站停站段的累计里程。 */
        public double currentDistance;
        /** 已经驶离本站多少米；为 0 说明还停在站台。 */
        public double distancePastStation;
    }
}
