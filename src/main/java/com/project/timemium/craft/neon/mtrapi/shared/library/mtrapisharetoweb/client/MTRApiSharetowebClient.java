package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.client;

import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import net.fabricmc.api.ClientModInitializer;

/**
 * 客户端入口。数据接口只依赖服务端数据，这里只做一次提示，
 * 免得玩家在单人游戏里看到 25566 已监听却不知道为什么。
 */
public class MTRApiSharetowebClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        MTRApiSharetoweb.LOGGER.info("MTRApiSharetoweb 客户端已加载：单人游戏会启动集成服务端，HTTP 接口随集成服务端一起开启");
    }
}
