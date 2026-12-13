package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import java.util.List;
import java.util.Set;

/**
 * {@link PathLayout} 的自检程序（不依赖测试框架，避免给模组构建引入额外依赖）。
 * <p>
 * 用假的 PathData（只要有 {@code savedRailBaseId} 与 {@code dwellTime} 两个字段即可，
 * PathLayout 是通过反射读的）覆盖：区间行驶、停靠站台、停稳容差、刚出车辆段、终到站、
 * 非站台停站段被排除、空路径。
 * <p>
 * 运行方式见 README 内的构建说明：{@code ./gradlew compileTestJava} 后
 * {@code java -cp build/classes/java/main:build/classes/java/test ...PathLayoutCheck}。
 */
public final class PathLayoutCheck {

    private static final double TOLERANCE = 0.75;
    private static final Set<Long> KNOWN_PLATFORMS = Set.of(101L, 102L, 103L);

    private static int failures;

    private PathLayoutCheck() {
    }

    public static void main(String[] args) {
        movingBetweenStations();
        stoppedAtPlatform();
        toleranceKeepsTrainAtPlatform();
        beforeFirstStation();
        atTerminus();
        nonPlatformStopsIgnored();
        noPathAtAll();

        if (failures == 0) {
            System.out.println("PathLayout 自检全部通过");
        } else {
            System.out.println("PathLayout 自检失败: " + failures + " 项");
            System.exit(1);
        }
    }

    /** 车辆段段(不停) → 站台101 → 区间 → 站台102 → 站台103。 */
    private static List<FakePathData> path() {
        return List.of(
                new FakePathData(11L, 0),
                new FakePathData(101L, 40),
                new FakePathData(0L, 0),
                new FakePathData(102L, 40),
                new FakePathData(103L, 40)
        );
    }

    private static List<Double> distances() {
        return List.of(0.0, 100.0, 300.0, 500.0, 900.0);
    }

    private static void movingBetweenStations() {
        final PathLayout.StopPosition stop =
                PathLayout.locate(path(), distances(), 600.0, KNOWN_PLATFORMS, TOLERANCE);
        check("行驶中-本站", 102L, stop.currentPlatformId);
        check("行驶中-上一站", 101L, stop.previousPlatformId);
        check("行驶中-下一站", 103L, stop.nextPlatformId);
        check("行驶中-本站里程", 500.0, stop.currentDistance);
        check("行驶中-已驶离", 100.0, stop.distancePastStation);
    }

    private static void stoppedAtPlatform() {
        final PathLayout.StopPosition stop =
                PathLayout.locate(path(), distances(), 500.0, KNOWN_PLATFORMS, TOLERANCE);
        check("停站-本站", 102L, stop.currentPlatformId);
        check("停站-未驶离", 0.0, stop.distancePastStation);
        check("停站-下一站", 103L, stop.nextPlatformId);
    }

    private static void toleranceKeepsTrainAtPlatform() {
        // 停稳瞬间 railProgress 可能比站台里程多出几十厘米，仍应算「在本站」
        final PathLayout.StopPosition stop =
                PathLayout.locate(path(), distances(), 500.6, KNOWN_PLATFORMS, TOLERANCE);
        check("容差-仍在本站", 102L, stop.currentPlatformId);
    }

    private static void beforeFirstStation() {
        final PathLayout.StopPosition stop =
                PathLayout.locate(path(), distances(), 50.0, KNOWN_PLATFORMS, TOLERANCE);
        check("出段-无本站", 0L, stop.currentPlatformId);
        check("出段-无上一站", 0L, stop.previousPlatformId);
        check("出段-下一站", 101L, stop.nextPlatformId);
    }

    private static void atTerminus() {
        final PathLayout.StopPosition stop =
                PathLayout.locate(path(), distances(), 950.0, KNOWN_PLATFORMS, TOLERANCE);
        check("终到-本站", 103L, stop.currentPlatformId);
        check("终到-上一站", 102L, stop.previousPlatformId);
        check("终到-无下一站", 0L, stop.nextPlatformId);
    }

    private static void nonPlatformStopsIgnored() {
        // 侧线（11）虽然 dwellTime > 0，但不在已知站台集合里，不能被当成车站
        final List<FakePathData> path = List.of(
                new FakePathData(11L, 40),
                new FakePathData(101L, 40)
        );
        final PathLayout.StopPosition stop =
                PathLayout.locate(path, List.of(0.0, 100.0), 20.0, KNOWN_PLATFORMS, TOLERANCE);
        check("侧线-不算本站", 0L, stop.currentPlatformId);
        check("侧线-下一站", 101L, stop.nextPlatformId);
    }

    private static void noPathAtAll() {
        final PathLayout.StopPosition stop =
                PathLayout.locate(List.of(), List.of(), 0.0, KNOWN_PLATFORMS, TOLERANCE);
        check("空路径-本站", 0L, stop.currentPlatformId);
        check("空路径-下一站", 0L, stop.nextPlatformId);
    }

    private static void check(String label, long expected, long actual) {
        if (expected != actual) {
            failures++;
            System.out.println("  FAIL " + label + ": 期望 " + expected + "，实际 " + actual);
        }
    }

    private static void check(String label, double expected, double actual) {
        if (Math.abs(expected - actual) > 1e-9) {
            failures++;
            System.out.println("  FAIL " + label + ": 期望 " + expected + "，实际 " + actual);
        }
    }

    /** 假的 mtr.path.PathData：字段名与真实类一致，供反射读取。 */
    private static final class FakePathData {
        public final long savedRailBaseId;
        public final int dwellTime;

        private FakePathData(long savedRailBaseId, int dwellTime) {
            this.savedRailBaseId = savedRailBaseId;
            this.dwellTime = dwellTime;
        }
    }
}
