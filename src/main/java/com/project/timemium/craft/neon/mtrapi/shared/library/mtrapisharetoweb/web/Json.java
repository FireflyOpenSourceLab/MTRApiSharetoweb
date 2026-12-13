package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * 全局 Gson 实例。序列化选项集中在这里改，避免各处不一致。
 */
public final class Json {

    /** 输出给接口用，不转义中文与 HTML 字符。 */
    public static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    private Json() {
    }
}
