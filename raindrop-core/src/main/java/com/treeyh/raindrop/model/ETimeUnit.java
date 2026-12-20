package com.treeyh.raindrop.model;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description:
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
public enum ETimeUnit {
    /**
     * 间隔单位，毫秒
     */
    Millisecond(1),
    /**
     * 间隔单位，秒
     */
    Second(2),
    /**
     * 间隔单位，分钟
     */
    Minuter(3),
    /**
     * 间隔单位，小时
     */
    Hour(4),
    /**
     * 间隔单位，天
     */
    Day(5);

    private final Integer type;

    ETimeUnit(Integer type) {
        this.type = type;
    }

    public Integer getType() {
        return this.type;
    }

    /**
     * 将毫秒时间戳按当前时间单位换算为对应时间片（对齐 Go 版 TimeUnit.FromUnixMilli）
     */
    public long fromUnixMilli(long timestampMilli) {
        switch (this) {
            case Second:
                return timestampMilli / 1000L;
            case Minuter:
                return timestampMilli / (60L * 1000L);
            case Hour:
                return timestampMilli / (60L * 60L * 1000L);
            case Day:
                return timestampMilli / (24L * 60L * 60L * 1000L);
            case Millisecond:
            default:
                return timestampMilli;
        }
    }

    public static ETimeUnit fromType(int type) {
        for (ETimeUnit unit : values()) {
            if (unit.type == type) {
                return unit;
            }
        }
        return null;
    }
}
