package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.MTRApiSharetoweb;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 模组配置，位于 {@code config/mtrapisharetoweb.json}。
 * 首次启动自动生成，改完可以用 {@code /mtrapi reload} 热重载。
 */
public class ApiConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String FILE_NAME = "mtrapisharetoweb.json";

    /** HTTP 监听端口。 */
    public int port = 25566;
    /** 监听地址，0.0.0.0 表示对外网开放；只想本机访问就改成 127.0.0.1。 */
    public String bindAddress = "0.0.0.0";
    /** 总开关。 */
    public boolean enabled = true;
    /**
     * 访问令牌。留空表示不鉴权（任何人可访问）。
     * 非空时需要在请求头 X-Api-Token 或查询参数 ?token= 中带上它。
     */
    public String accessToken = "";
    /** 是否允许浏览器跨域访问（给网页地图用，通常保持 true）。 */
    public boolean allowCors = true;
    /** 线网快照缓存时间（毫秒），避免每次请求都让主线程重算。 */
    public int snapshotCacheMillis = 1000;
    /** 等待服务器主线程的超时时间（毫秒）。 */
    public int requestTimeoutMillis = 5000;
    /** HTTP 工作线程数。 */
    public int threadPoolSize = 4;
    /** 是否在控制台打印每个请求。 */
    public boolean logRequests = false;
    /** 是否在接口里输出被 MTR 隐藏的线路。 */
    public boolean includeHiddenRoutes = false;
    /** 是否输出玩家坐标（关掉只给名称/维度/延迟）。 */
    public boolean includePlayerCoordinates = true;

    // ---------------------------------------------------------------- 聚合帧（/api/v1/all）

    /**
     * 聚合帧的后台重建间隔（毫秒）。默认 2000，即每 2 秒把线路、车站、到站、玩家、乘车状态
     * 整体重读一遍并预序列化成 JSON。请求进来时直接吐这一帧，不再触碰服务器主线程。
     */
    public int refreshIntervalMillis = 2000;
    /** 聚合帧里是否带上各车站的到站信息。站很多、只关心线网时关掉可以显著降负载。 */
    public boolean includeArrivalsInBundle = true;
    /** 聚合帧里每个车站最多带几班到站。 */
    public int bundleArrivalsPerStation = 3;
    /**
     * 聚合帧里最多为多少个车站计算到站（换乘站优先，其次经过线路多的）。
     * 0 表示不限制；站数超过这个值时其余车站的到站会在帧里缺席，但车站本身仍在 stations 里。
     */
    public int bundleMaxStationsWithArrivals = 150;

    public static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    /** 读取配置，文件不存在时写入一份默认值；解析失败时回退默认值并提示。 */
    public static ApiConfig load() {
        final Path path = path();
        try {
            if (!Files.exists(path)) {
                final ApiConfig config = new ApiConfig();
                config.save();
                MTRApiSharetoweb.LOGGER.info("已生成默认配置: {}", path);
                return config;
            }
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                final ApiConfig config = GSON.fromJson(reader, ApiConfig.class);
                if (config == null) {
                    throw new JsonSyntaxException("配置内容为空");
                }
                config.normalize();
                return config;
            }
        } catch (JsonSyntaxException exception) {
            MTRApiSharetoweb.LOGGER.error("配置文件格式错误，本次使用默认配置: {}", exception.getMessage());
        } catch (IOException exception) {
            MTRApiSharetoweb.LOGGER.error("读取配置失败: {}", exception.getMessage());
        }
        return new ApiConfig();
    }

    public void save() {
        final Path path = path();
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException exception) {
            MTRApiSharetoweb.LOGGER.error("写入配置失败: {}", exception.getMessage());
        }
    }

    /** 把明显不合理的值拉回合法区间，避免端口越界之类的问题。 */
    private void normalize() {
        if (port < 1 || port > 65535) {
            MTRApiSharetoweb.LOGGER.warn("端口 {} 非法，回退到 25566", port);
            port = 25566;
        }
        if (bindAddress == null || bindAddress.isBlank()) {
            bindAddress = "0.0.0.0";
        }
        if (threadPoolSize < 1) {
            threadPoolSize = 1;
        }
        if (snapshotCacheMillis < 0) {
            snapshotCacheMillis = 0;
        }
        if (requestTimeoutMillis < 500) {
            requestTimeoutMillis = 500;
        }
        if (accessToken == null) {
            accessToken = "";
        }
        if (refreshIntervalMillis < 200) {
            MTRApiSharetoweb.LOGGER.warn("refreshIntervalMillis {} 过小，按 200ms 处理", refreshIntervalMillis);
            refreshIntervalMillis = 200;
        }
        bundleArrivalsPerStation = Math.max(1, Math.min(20, bundleArrivalsPerStation));
        if (bundleMaxStationsWithArrivals < 0) {
            bundleMaxStationsWithArrivals = 0;
        }
    }

    public boolean hasToken() {
        return accessToken != null && !accessToken.isBlank();
    }

    public String baseUrl() {
        final String host = "0.0.0.0".equals(bindAddress) || "::".equals(bindAddress) ? "localhost" : bindAddress;
        return "http://" + host + ":" + port;
    }
}
