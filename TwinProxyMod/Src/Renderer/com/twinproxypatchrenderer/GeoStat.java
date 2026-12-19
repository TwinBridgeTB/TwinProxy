package com.twinproxypatchrenderer;

import java.util.concurrent.atomic.AtomicLong;

// 渲染与下行包计数，HUD 只读；速率每秒滚一次
public final class GeoStat {

    public static final AtomicLong PKT = new AtomicLong();
    public static final AtomicLong BYTES = new AtomicLong();
    // 四档包长：<64 / <512 / <4K / >=4K
    public static final AtomicLong B1 = new AtomicLong();
    public static final AtomicLong B2 = new AtomicLong();
    public static final AtomicLong B3 = new AtomicLong();
    public static final AtomicLong B4 = new AtomicLong();
    // 本帧自绘的实体数 / cube 数
    public static final AtomicLong DRAWN = new AtomicLong();
    public static final AtomicLong CUBES = new AtomicLong();
    public static final AtomicLong RELOAD = new AtomicLong();
    public static final AtomicLong GEO_RELOAD = new AtomicLong();

    public static volatile String LAST_TEX = "-";
    // 最近一次自绘的 animId，调参与快照拿它当目标
    public static volatile int LAST_ID = -1;
    // 最近一次自绘的骨骼名，供线框面板列出来
    public static volatile String[] BONES = new String[0];
    public static volatile long RATE_PKT;
    public static volatile long RATE_BYTES;

    private static long lastT = System.currentTimeMillis();
    private static long lastP;
    private static long lastB;

    private GeoStat() {}

    public static void packet(int len) {
        PKT.incrementAndGet();
        BYTES.addAndGet(len);
        if (len < 64) B1.incrementAndGet();
        else if (len < 512) B2.incrementAndGet();
        else if (len < 4096) B3.incrementAndGet();
        else B4.incrementAndGet();
    }

    public static void tick() {
        long now = System.currentTimeMillis();
        long dt = now - lastT;
        if (dt < 1000L) return;
        long p = PKT.get();
        long b = BYTES.get();
        RATE_PKT = (p - lastP) * 1000L / dt;
        RATE_BYTES = (b - lastB) * 1000L / dt;
        lastP = p;
        lastB = b;
        lastT = now;
    }
}
