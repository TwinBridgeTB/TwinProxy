package com.twinproxypatch.handler;

import com.twinproxypatch.PatchConfig;

/* 跨版本包 ID 映射表（B 端 1.21.11 → A 端 1.21.8，仅 S→C 方向）。 */
public final class IdRewriteHandler {

    private IdRewriteHandler() {}

    /* B 端（1.21.11，沿用 1.21.9 协议）S→C 包表长度。 */
    public static final int ENTRIES_1_21_11 = 139;

    /* v1.1.6.8: B 端（139 项表）解码前是否应把 A 端 1.21.8 的包 ID 逆推成 B 端 ID。 */
    public static boolean shouldRewriteNet(int entriesSize) {
        PatchConfig c = PatchConfig.CURRENT;
        if (c != null && c.packetIdRewrite != null && !c.packetIdRewrite.enabled) {
            return false;
        }
        return entriesSize == ENTRIES_1_21_11;
    }

    /** v1.1.6.8: A 端 1.21.8 ID → B 端 1.21.11 ID（A_TO_NET 查表）；-2 = 无映射，调用方原样透传 */
    public static int mapAtoNet(int aId) {
        if (aId < 0 || aId >= A_TO_NET.length) {
            return -2;
        }
        return A_TO_NET[aId];
    }

    /* B 端（1.21.11 / 1.21.9 协议）ID → A 端（1.21.8）ID 的<b>基表</b>。 */
    private static final int[] NET_TO_A = new int[256];
    static {
        java.util.Arrays.fill(NET_TO_A, -2);
        // ---- B 端 1.21.11 -> A 端 1.21.8（S→C 反向映射，实测表生成） ----
        // 数据来源：网易客户端 jar 实解（1.21.8 srg / 1.21.11 patched），两端均等于 Mojang 原版表
        // 134 项一一对应；A 端不存在的 5 个包保持 -2
        NET_TO_A[30] = 26;
        NET_TO_A[31] = 27;
        NET_TO_A[32] = 28;
        NET_TO_A[33] = 29;
        NET_TO_A[34] = 30;
        NET_TO_A[35] = 31;
        NET_TO_A[36] = 32;
        NET_TO_A[37] = 33;
        NET_TO_A[38] = 34;
        NET_TO_A[40] = 35;
        NET_TO_A[41] = 36;
        NET_TO_A[42] = 37;
        NET_TO_A[43] = 38;
        NET_TO_A[44] = 39;
        NET_TO_A[45] = 40;
        NET_TO_A[46] = 41;
        NET_TO_A[47] = 42;
        NET_TO_A[48] = 43;
        NET_TO_A[49] = 44;
        NET_TO_A[50] = 45;
        NET_TO_A[51] = 46;
        NET_TO_A[52] = 47;
        NET_TO_A[53] = 48;
        NET_TO_A[54] = 49;
        NET_TO_A[55] = 50;
        NET_TO_A[56] = 51;
        NET_TO_A[57] = 52;
        NET_TO_A[58] = 53;
        NET_TO_A[59] = 54;
        NET_TO_A[60] = 55;
        NET_TO_A[61] = 56;
        NET_TO_A[62] = 57;
        NET_TO_A[63] = 58;
        NET_TO_A[64] = 59;
        NET_TO_A[65] = 60;
        NET_TO_A[66] = 61;
        NET_TO_A[67] = 62;
        NET_TO_A[68] = 63;
        NET_TO_A[69] = 64;
        NET_TO_A[70] = 65;
        NET_TO_A[71] = 66;
        NET_TO_A[72] = 67;
        NET_TO_A[73] = 68;
        NET_TO_A[74] = 69;
        NET_TO_A[75] = 70;
        NET_TO_A[76] = 71;
        NET_TO_A[77] = 72;
        NET_TO_A[78] = 73;
        NET_TO_A[79] = 74;
        NET_TO_A[80] = 75;
        NET_TO_A[81] = 76;
        NET_TO_A[82] = 77;
        NET_TO_A[83] = 78;
        NET_TO_A[84] = 79;
        NET_TO_A[85] = 80;
        NET_TO_A[86] = 81;
        NET_TO_A[87] = 82;
        NET_TO_A[88] = 83;
        NET_TO_A[89] = 84;
        NET_TO_A[90] = 85;
        NET_TO_A[91] = 86;
        NET_TO_A[92] = 87;
        NET_TO_A[93] = 88;
        NET_TO_A[94] = 89;
        NET_TO_A[95] = 90;
        NET_TO_A[96] = 91;
        NET_TO_A[97] = 92;
        NET_TO_A[98] = 93;
        NET_TO_A[99] = 94;
        NET_TO_A[100] = 95;
        NET_TO_A[101] = 96;
        NET_TO_A[102] = 97;
        NET_TO_A[103] = 98;
        NET_TO_A[104] = 99;
        NET_TO_A[105] = 100;
        NET_TO_A[106] = 101;
        NET_TO_A[107] = 102;
        NET_TO_A[108] = 103;
        NET_TO_A[109] = 104;
        NET_TO_A[110] = 105;
        NET_TO_A[111] = 106;
        NET_TO_A[112] = 107;
        NET_TO_A[113] = 108;
        NET_TO_A[114] = 109;
        NET_TO_A[115] = 110;
        NET_TO_A[116] = 111;
        NET_TO_A[117] = 112;
        NET_TO_A[118] = 113;
        NET_TO_A[119] = 114;
        NET_TO_A[120] = 115;
        NET_TO_A[121] = 116;
        NET_TO_A[122] = 117;
        NET_TO_A[123] = 118;
        NET_TO_A[124] = 119;
        NET_TO_A[125] = 120;
        NET_TO_A[126] = 121;
        NET_TO_A[127] = 122;
        NET_TO_A[128] = 123;
        NET_TO_A[129] = 124;
        NET_TO_A[130] = 125;
        NET_TO_A[131] = 126;
        NET_TO_A[132] = 127;
        NET_TO_A[133] = 128;
        NET_TO_A[134] = 129;
        NET_TO_A[135] = 130;
        NET_TO_A[136] = 131;
        NET_TO_A[137] = 132;
        NET_TO_A[138] = 133;
        // 26~29 / 39 保持 -2（A 端 1.21.8 没有 debug*/game_test_highlight_pos，不需要刻意标 -1）
    }

    /* v1.1.5.0: A 端（1.21.8）ID → B 端（1.21.9 协议）ID，上行 A→B 用。 */
    private static final int[] A_TO_NET = new int[256];
    static {
        java.util.Arrays.fill(A_TO_NET, -2);
        for (int net = 0; net < NET_TO_A.length; net++) {
            int a = NET_TO_A[net];
            if (a >= 0) {
                A_TO_NET[a] = net;
            }
        }
    }

    /** 上行日志节流（前 40 条明细，之后静默，避免刷屏） */
    private static final java.util.concurrent.atomic.AtomicInteger OUT_LOG =
            new java.util.concurrent.atomic.AtomicInteger();

    /* 上行 A→B：A 端写出的包 ID → B 端期望的包 ID。 */
    public static int mapOutbound(int aId) {
        if (aId < 0 || aId >= A_TO_NET.length) {
            return aId;
        }
        int mapped = A_TO_NET[aId];
        if (mapped < 0) {
            if (fallbackForward() && OUT_LOG.getAndIncrement() < 40) {
                com.twinproxypatch.PatchLog.info("idrw: 上行未匹配 id=" + aId + "，原样透传");
            }
            return aId;
        }
        if (OUT_LOG.getAndIncrement() < 40) {
            com.twinproxypatch.PatchLog.info("idrw: 上行 REWRITE " + aId + " -> " + mapped);
        }
        return mapped;
    }

    /** 上行改写是否启用（配置缺失时按关闭处理，保证默认不改变现有链路） */
    public static boolean outboundEnabled() {
        try {
            com.twinproxypatch.PatchConfig c = com.twinproxypatch.PatchConfig.CURRENT;
            if (c != null && c.packetIdRewrite != null) {
                return c.packetIdRewrite.enabled && c.packetIdRewrite.outbound;
            }
        } catch (Throwable ignored) {
            // 配置不可用（Agent 早期阶段）→ 按关闭处理
        }
        return false;
    }

    /** 查不到映射时是否原样透传（默认 true：不吞包） */
    public static boolean fallbackForward() {
        try {
            com.twinproxypatch.PatchConfig c = com.twinproxypatch.PatchConfig.CURRENT;
            if (c != null && c.packetIdRewrite != null) {
                return c.packetIdRewrite.fallbackForward;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }
}
