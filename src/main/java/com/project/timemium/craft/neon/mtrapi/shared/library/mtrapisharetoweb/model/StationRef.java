package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.model;

/**
 * 车站引用，用于「可换乘车站」「终点站」等场景。
 */
public class StationRef {
    public long id;
    public String name = "";

    public StationRef() {
    }

    public StationRef(long id, String name) {
        this.id = id;
        this.name = name;
    }
}
