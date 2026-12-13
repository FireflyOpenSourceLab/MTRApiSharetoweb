package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

/**
 * MTR 数据不可用（未安装或版本不兼容）时抛出。
 */
public class MtrUnavailableException extends RuntimeException {
    public MtrUnavailableException(String message) {
        super(message);
    }

    public MtrUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
