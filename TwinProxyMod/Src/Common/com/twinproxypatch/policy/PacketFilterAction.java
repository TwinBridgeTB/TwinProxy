package com.twinproxypatch.policy;

/* 包过滤动作（借鉴 Vape InvCleaner 的 InventoryFilterAction 设计）： */
public enum PacketFilterAction {

    PASS("pass", "透传"),
    DROP("drop", "丢弃"),
    REWRITE("rewrite", "重写ID");

    private final String name;
    private final String description;

    PacketFilterAction(String name, String description) {
        this.name = name;
        this.description = description;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    /** 从配置字符串反序列化；未知值回退 PASS（安全默认，绝不误吞包） */
    public static PacketFilterAction fromName(String s) {
        if (s == null) {
            return PASS;
        }
        for (PacketFilterAction a : values()) {
            if (a.name.equalsIgnoreCase(s.trim())) {
                return a;
            }
        }
        return PASS;
    }
}
