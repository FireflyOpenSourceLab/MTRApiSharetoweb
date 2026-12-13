package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import net.minecraft.server.MinecraftServer;

/**
 * 运行时选择 MTR 实现：
 * 存在 {@code org.mtr.core.simulation.Simulator} 就是 4.x/5.x，否则退回 3.x 的 {@code mtr.data} 结构。
 */
public final class MtrProviders {

    private MtrProviders() {
    }

    public static MtrProvider create(MinecraftServer server) {
        final MtrBridge bridge = new MtrBridge(server);
        if (MtrReflect.loadClass("org.mtr.core.simulation.Simulator") != null) {
            final Mtr4Provider provider = new Mtr4Provider();
            if (provider.available()) {
                return provider;
            }
            MTRApiSharetoweb.LOGGER.warn("检测到 MTR 4.x，但数据绑定失败: {}", provider.unavailableReason());
            // 极少见：core 的类在、但 Main 尚未初始化。此时若 3.x 的桥接反而可用就用它。
            if (bridge.available()) {
                return bridge;
            }
            return provider;
        }
        if (!bridge.available()) {
            MTRApiSharetoweb.LOGGER.warn("MTR 数据不可用: {}", bridge.unavailableReason());
        }
        return bridge;
    }
}
