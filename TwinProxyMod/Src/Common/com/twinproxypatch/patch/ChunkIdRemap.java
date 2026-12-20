package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;

/* chunk 包体解析/改写（结构探测版）。 */
public final class ChunkIdRemap {

    /** A 端 BedrockLoader 自定义方块状态 id 区间 */
    public static final int CUSTOM_MIN = 27946;
    public static final int CUSTOM_MAX = 30130;

    private static volatile int placeholderId = -1;
    private static volatile boolean initFailed = false;

    private static final java.util.concurrent.atomic.AtomicLong chunkPkts =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong chunkChanged =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong chunkRejected =
            new java.util.concurrent.atomic.AtomicLong();
    // v1.2.5.2: 与 chunkRejected 分开。扫描成功但包内没有窗口内 id（Via 已在代理层转完）
    // 属于正常无事可做，不是失败,之前混在"放弃"里，日志读起来像出错。
    private static final java.util.concurrent.atomic.AtomicLong chunkNoop =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong variantNoLen =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong variantWithLen =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong idsReplaced =
            new java.util.concurrent.atomic.AtomicLong();

    /** v1.1.8.5: 落笔后回扫,本应清零，非 0 说明有窗口内 id 没被替换（结构性漏改） */
    private static final java.util.concurrent.atomic.AtomicLong residualIds =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong residualChunks =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicInteger chunkLogged =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicInteger dumped =
            new java.util.concurrent.atomic.AtomicInteger();

    // v1.1.8.7: 原来是硬编码 D:\...\Temp\FenXiTemp\chunkdump,换机器/换实例必然写不出来，
    // 且每次仍会抛异常刷日志。改为相对路径（与 PacketDecoderMixin 的诊断目录保持一致），
    // 需要指到别处时用 -Dtwinproxy.chunkdump=<绝对路径> 覆盖。
    private static final String DUMP_DIR =
            System.getProperty("twinproxy.chunkdump", "logs/twinproxy_diag/chunkdump");

    private ChunkIdRemap() {
    }

    public static int placeholder() {
        int p = placeholderId;
        if (p >= 0)
            return p;
        if (initFailed)
            return 1;
        synchronized (ChunkIdRemap.class) {
            if (placeholderId < 0 && !initFailed) {
                try {
                    placeholderId = resolveDirtId();
                } catch (Throwable t) {
                    initFailed = true;
                    placeholderId = 1;
                    PatchLog.warn("chunkremap: 解析 dirt id 失败，退回 stone(1): " + t);
                }
            }
            return placeholderId < 0 ? 1 : placeholderId;
        }
    }

    private static int resolveDirtId() throws Exception {
        Class<?> blockCls = Class.forName("net.minecraft.class_2248");
        java.lang.reflect.Field f = blockCls.getField("field_10651");
        Object idMap = f.get(null);
        java.lang.reflect.Method sizeM = idMap.getClass().getMethod("method_10204");
        java.lang.reflect.Method getM = idMap.getClass().getMethod("method_10200", int.class);
        int n = (Integer) sizeM.invoke(idMap);
        for (int i = 0; i < n && i < 256; i++) {
            Object st = getM.invoke(idMap, i);
            if (st == null)
                continue;
            if (String.valueOf(st).contains("minecraft:dirt}"))
                return i;
        }
        return 1;
    }

    /* 该 id 已在 B 端注册成真方块时，包层不要动它。 */
    private static boolean keepForMixin(int id) {
        try {
            return com.twinproxypatch.patch.BlockRegistrar.stateFor(id) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 入口：只处理 chunk（block_update 交给 byId 钩子） */
    public static boolean handle(String typeName, byte[] body) {
        if (typeName == null || body == null || body.length < 8)
            return false;
        if (typeName.indexOf("level_chunk_with_light") < 0)
            return false;
        dump(body);
        try {
            // v1.2.4.0: Via 已先行降级过,先按记账把原始 id 写回，再走原逻辑
            viaPost(body);
            return rewriteChunk(body);
        } catch (Throwable t) {
            chunkRejected.incrementAndGet();
            PatchLog.warn("chunkremap: chunk 原样透传 len=" + body.length + ": " + t);
            return false;
        }
    }

    /** 前 4 个 chunk 包体落盘，供离线核对结构 */
    private static void dump(byte[] body) {
        int n = dumped.incrementAndGet();
        if (n > 4)
            return;
        try {
            java.nio.file.Path dir = java.nio.file.Paths.get(DUMP_DIR);
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path f = dir.resolve("raw_" + n + ".bin");
            java.nio.file.Files.write(f, body);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(body.length, 40); i++)
                sb.append(String.format("%02X ", body[i] & 0xFF));
            PatchLog.info("chunkremap: dump " + f + " len=" + body.length + " head=" + sb);
        } catch (Throwable t) {
            PatchLog.warn("chunkremap: dump 失败: " + t);
        }
    }

    public static void reportIfNeeded() {
        long c = chunkPkts.incrementAndGet();
        if (c % 64 == 0) {
            PatchLog.info("chunkremap: chunk=" + c + " 已改=" + chunkChanged.get()
                    + " 无需改=" + chunkNoop.get() + " 失败=" + chunkRejected.get()
                    + " 结构[有长度字段]=" + variantWithLen.get()
                    + " 结构[无长度字段]=" + variantNoLen.get() + " id替换=" + idsReplaced.get()
                    + " 残留=" + residualIds.get() + "(chunk " + residualChunks.get() + ")"
                    + " 占位=" + placeholder()
                    + " | via[前=" + viaPrePkts.get() + "包/" + viaPreHits.get() + "id 后=" + viaPostHits.get() + "id]");
        }
    }

    private static boolean rewriteChunk(byte[] b) {
        Cur c = new Cur(b, 0, b.length);
        c.skip(8);
        int hCount = c.varint();
        if (hCount < 0 || hCount > 24)
            throw new IllegalArgumentException("heightmaps count " + hCount);
        for (int i = 0; i < hCount; i++) {
            c.varint();
            int longs = c.varint();
            if (longs < 0 || longs > 4096)
                throw new IllegalArgumentException("heightmap longs " + longs);
            c.skip(longs * 8);
        }
        int dataLen = c.varint();
        int dataStart = c.pos;
        if (dataLen <= 0 || dataStart + dataLen > b.length)
            throw new IllegalArgumentException("chunkData len " + dataLen + " @" + dataStart);
        int dataEnd = dataStart + dataLen;

        // 先试"无长度字段"（1.21.11 实测方向），失败再试"有长度字段"(1.21.8 方向)
        Edits ed = new Edits();
        boolean ok = scan(b, dataStart, dataEnd, false, ed);
        boolean usedWithLen = false;
        if (ok) {
            variantNoLen.incrementAndGet();
        } else {
            ed = new Edits();
            ok = scan(b, dataStart, dataEnd, true, ed);
            if (ok) {
                usedWithLen = true;
                variantWithLen.incrementAndGet();
            }
        }
        if (!ok) {
            chunkRejected.incrementAndGet();
            return false;
        }
        if (ed.isEmpty()) {
            // v1.2.5.2: 结构可解析、但没有需要改的 id , 正常跳过，不算失败
            chunkNoop.incrementAndGet();
            return false;
        }
        ed.apply(b);
        chunkChanged.incrementAndGet();
        // v1.1.8.6: 回扫必须用落笔时同一种结构，否则必然"结构断裂"（假阴性）
        int resid = verify(b, dataStart, dataEnd, usedWithLen);
        int ci = chunkLogged.incrementAndGet();
        if (ci <= 12) {
            PatchLog.info("chunkremap: [chunk @ " + be32(b, 0) + "," + be32(b, 4) + "] 改="
                    + (ed.varN + ed.longN) + " 残留=" + resid);
        }
        return true;
    }

    /** v1.1.8.5: 改后回扫。返回残留的窗口内 id 个数；-1 表示回扫结构断裂（落笔破坏了结构） */
    private static int verify(byte[] b, int dataStart, int dataEnd, boolean withLen) {
        Edits counter = new Edits();
        counter.counting = true;
        boolean ok;
        try {
            ok = scan(b, dataStart, dataEnd, withLen, counter);
        } catch (Throwable t) {
            PatchLog.warn("chunkremap: 改后回扫异常（落笔可能破坏结构）: " + t);
            return -1;
        }
        if (!ok) {
            PatchLog.warn("chunkremap: 改后回扫结构断裂（落笔破坏了结构）");
            return -1;
        }
        if (counter.count > 0) {
            residualIds.addAndGet(counter.count);
            residualChunks.incrementAndGet();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(counter.count, 8); i++) {
                if (i > 0) sb.append(',');
                sb.append(counter.sample[i]);
            }
            PatchLog.warn("chunkremap: 残留窗口内 id " + counter.count + " 个 sample=[" + sb + "]");
        }
        return counter.count;
    }

    // ==================== v1.2.4.0: Via 前后桥 ====================
    /* ViaFabricPlus 的 ViaDecodeHandler 位于 PacketDecoder 上游，先于本类的 */
    private static final int VIA_PH = 16384;

    /** (chunk, section, 索引) → 原始 id；上限 8192 条，超出淘汰最旧 */
    private static final java.util.Map<Long, Integer> VIA_REC =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<Long, Integer>(2048, 0.75f, false) {
                        @Override
                        protected boolean removeEldestEntry(java.util.Map.Entry<Long, Integer> e) {
                            return size() > 8192;
                        }
                    });

    private static final java.util.concurrent.atomic.AtomicLong viaPreHits =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong viaPrePkts =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong viaPostHits =
            new java.util.concurrent.atomic.AtomicLong();

    /** (chunkX, chunkZ, section) 组合成查表基址；section 占 16 位，索引另占 16 位 */
    private static long viaBase(byte[] b, int section) {
        long cx = be32(b, 0) & 0x3FFFFFL;
        long cz = be32(b, 4) & 0x3FFFFFL;
        return (cx << 36) | (cz << 16) | ((long) (section & 0xFFFF));
    }

    private static long viaKey(byte[] b, int section, int idx) {
        return (viaBase(b, section) << 16) | (idx & 0xFFFF);
    }

    public static long viaPreCount() {
        return viaPreHits.get();
    }

    public static long viaPostCount() {
        return viaPostHits.get();
    }

    /** Via 之前：窗口内 id → 等长原版占位，并记账。返回是否发生改写 */
    public static boolean viaPre(byte[] b) {
        viaPrePkts.incrementAndGet();
        return viaPass(b, true);
    }

    /** Via 之后：按 (chunk, section, 索引) 把占位写回原始 id */
    public static boolean viaPost(byte[] b) {
        return viaPass(b, false);
    }

    private static boolean viaPass(byte[] b, boolean pre) {
        if (b == null || b.length < 32)
            return false;
        // 两种 chunk 结构（palette 后是否带 longCount）依次试；解析失败的那次不落笔
        for (int variant = 0; variant < 2; variant++) {
            boolean withLen = variant == 1;
            java.util.ArrayList<int[]> edits = new java.util.ArrayList<int[]>();
            java.util.HashMap<Long, Integer> rec = new java.util.HashMap<Long, Integer>();
            try {
                Cur c = new Cur(b, 0, b.length);
                c.skip(8);
                int hCount = c.varint();
                if (hCount < 0 || hCount > 24)
                    continue;
                for (int i = 0; i < hCount; i++) {
                    c.varint();
                    int longs = c.varint();
                    if (longs < 0 || longs > 4096)
                        throw new IllegalArgumentException("heightmap longs " + longs);
                    c.skip(longs * 8);
                }
                int dataLen = c.varint();
                int dataStart = c.pos;
                if (dataLen <= 0 || dataStart + dataLen > b.length)
                    continue;
                int dataEnd = dataStart + dataLen;

                Cur s = new Cur(b, dataStart, dataEnd);
                int sec = 0;
                boolean ok = true;
                while (s.pos < dataEnd) {
                    s.skip(2);
                    if (!viaContainer(s, 4096, true, withLen, pre, b, sec, rec, edits)) {
                        ok = false;
                        break;
                    }
                    if (!viaContainer(s, 64, false, withLen, pre, b, sec, rec, edits)) {
                        ok = false;
                        break;
                    }
                    if (++sec > 40) {
                        ok = false;
                        break;
                    }
                }
                if (!ok || s.pos != dataEnd || sec < 1)
                    continue;

                // 结构完整才落笔（等长改写，直接覆盖原字节位）
                for (int i = 0; i < edits.size(); i++) {
                    int[] e = edits.get(i);
                    writeVarintAt(b, e[0], e[1], e[2]);
                }
                if (pre) {
                    if (rec.isEmpty())
                        return false;
                    for (java.util.Map.Entry<Long, Integer> en : rec.entrySet()) {
                        VIA_REC.put(en.getKey(), en.getValue());
                    }
                    viaPreHits.addAndGet(rec.size());
                    return true;
                }
                if (!edits.isEmpty())
                    viaPostHits.addAndGet(edits.size());
                return !edits.isEmpty();
            } catch (Throwable t) {
                // 这轮结构不符，试下一种
            }
        }
        return false;
    }

    private static boolean viaContainer(Cur c, int entryCount, boolean blocks, boolean withLen,
                                       boolean pre, byte[] b, int sec,
                                       java.util.HashMap<Long, Integer> rec,
                                       java.util.ArrayList<int[]> edits) {
        int bits = c.u8();
        if (bits == 0) {
            int at = c.pos;
            int len = c.varintLength(at);
            int val = c.varintAt(at, len);
            if (blocks)
                viaOne(b, sec, 0, at, len, val, pre, rec, edits);
            c.pos = at + len;
            return true;
        }
        if (bits < 1 || bits > 32)
            return false;
        int perLong = 64 / bits;
        int expect = (entryCount + perLong - 1) / perLong;
        if (bits <= 8) {
            int palLen = c.varint();
            if (palLen < 0 || palLen > 4096)
                return false;
            for (int i = 0; i < palLen; i++) {
                int at = c.pos;
                int len = c.varintLength(at);
                int val = c.varintAt(at, len);
                if (blocks)
                    viaOne(b, sec, i, at, len, val, pre, rec, edits);
                c.pos = at + len;
            }
        }
        int longs = expect;
        if (withLen) {
            longs = c.varint();
            if (longs != expect)
                return false;
        }
        c.skip(longs * 8);
        return true;
    }

    /** 单个 palette 项的判定：pre 记账换占位，post 查账写回 */
    private static void viaOne(byte[] b, int sec, int idx, int at, int len, int val,
                               boolean pre, java.util.HashMap<Long, Integer> rec,
                               java.util.ArrayList<int[]> edits) {
        if (pre) {
            if (val >= CUSTOM_MIN && val <= CUSTOM_MAX) {
                rec.put(viaKey(b, sec, idx), val);
                if (len == 3)
                    edits.add(new int[] { at, len, VIA_PH });
            }
        } else {
            Integer orig = VIA_REC.get(viaKey(b, sec, idx));
            if (orig != null && orig.intValue() != val)
                edits.add(new int[] { at, len, orig.intValue() });
        }
    }

    private static void writeVarintAt(byte[] b, int off, int len, int val) {
        int v = val;
        for (int i = 0; i < len; i++) {
            b[off + i] = (byte) ((v & 0x7F) | (i < len - 1 ? 0x80 : 0));
            v >>>= 7;
        }
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    /** 整段扫描；withLen=true 表示调色板后带 varint longCount */
    private static boolean scan(byte[] b, int dataStart, int dataEnd, boolean withLen, Edits ed) {
        Cur s = new Cur(b, dataStart, dataEnd);
        int ph = placeholder();
        int sections = 0;
        while (s.pos < dataEnd) {
            s.skip(2);
            if (!container(s, 4096, true, ph, ed, withLen))
                return false;
            if (!container(s, 64, false, -1, ed, withLen))
                return false;
            if (++sections > 40)
                return false;
        }
        // v1.1.8.9: 原来要求 sections >= 2,单段 chunk（单段维度、全空区块、被裁剪的小区块）
        // 会被一概判"结构不符"而原样透传，里面的自定义 id 就留在流里。
        // 结构合法性已经由三件事保证：游标精确走到 dataEnd、每段两个容器各按
        // perLong/expect 校验 long 数、段数上限 40。单段是合法结构，不该拒。
        return s.pos == dataEnd && sections >= 1;
    }

    private static boolean container(Cur c, int entryCount, boolean blockStates, int ph, Edits ed, boolean withLen) {
        int bits = c.u8();
        if (bits == 0) {
            int at = c.pos;
            int len = c.varintLength(at);
            int val = c.varintAt(at, len);
            if (ph >= 0 && val >= CUSTOM_MIN && val <= CUSTOM_MAX && !keepForMixin(val)) {
                ed.addVar(at, len, ph);
                idsReplaced.incrementAndGet();
            }
            c.pos = at + len;
            return true;
        }
        if (bits < 1 || bits > 32)
            return false;
        int perLong = 64 / bits;
        int expect = (entryCount + perLong - 1) / perLong;
        if (bits <= 8) {
            int palLen = c.varint();
            if (palLen < 0 || palLen > 4096)
                return false;
            for (int i = 0; i < palLen; i++) {
                int at = c.pos;
                int len = c.varintLength(at);
                int val = c.varintAt(at, len);
                if (ph >= 0 && val >= CUSTOM_MIN && val <= CUSTOM_MAX && !keepForMixin(val)) {
                    ed.addVar(at, len, ph);
                    idsReplaced.incrementAndGet();
                }
                c.pos = at + len;
            }
        }
        int longs = expect;
        if (withLen) {
            longs = c.varint();
            if (longs != expect)
                return false;                          // 结构不符，直接判失败（不落笔）
        }
        int longStart = c.pos;
        c.skip(longs * 8);
        if (ph >= 0 && bits > 8)
            repackDirect(c.b, longStart, longs, bits, perLong, ph, ed);
        return true;
    }

    private static void repackDirect(byte[] b, int off, int longs, int bits, int perLong, int ph, Edits ed) {
        // v1.1.8.6: 掩码必须按 long 算，int 的 1<<31 会溢出成 0/负数
        long mask = (1L << bits) - 1L;
        int phMasked = (int) (((long) ph) & mask);
        for (int i = 0; i < longs; i++) {
            long v = readLongBE(b, off + i * 8);
            long nv = v;
            for (int k = 0; k < perLong; k++) {
                int val = (int) ((v >>> (k * bits)) & mask);
                if (val >= CUSTOM_MIN && val <= CUSTOM_MAX) {
                    if (keepForMixin(val))
                        continue;                       // 注册过的交给 byId 钩子，包体不动
                    if (ed.counting) {
                        ed.noteResidual(val);          // 回扫：只记样本，不动字节
                        continue;
                    }
                    nv &= ~(mask << (k * bits));
                    nv |= ((long) phMasked & mask) << (k * bits);
                    idsReplaced.incrementAndGet();
                }
            }
            if (!ed.counting && nv != v)
                ed.addLong(off + i * 8, nv);
        }
    }

    // ------------------------------------------------------------- helpers

    private static final class Edits {
        private int[] varOff = new int[16];
        private int[] varLen = new int[16];
        private int[] varVal = new int[16];
        private int varN;
        private long[] longOff = new long[8];
        private long[] longVal = new long[8];
        private int longN;
        /** v1.1.8.5: 回扫模式,只计数 + 留样本，不记录/不落笔 */
        boolean counting;
        int count;
        final int[] sample = new int[8];

        private void record(int val) {
            if (count < sample.length)
                sample[count] = val;
            count++;
        }

        void addVar(int off, int len, int val) {
            if (counting) {
                record(val);
                return;
            }
            if (varN == varOff.length) {
                varOff = java.util.Arrays.copyOf(varOff, varN * 2);
                varLen = java.util.Arrays.copyOf(varLen, varN * 2);
                varVal = java.util.Arrays.copyOf(varVal, varN * 2);
            }
            varOff[varN] = off;
            varLen[varN] = len;
            varVal[varN] = val;
            varN++;
        }

        void addLong(long off, long val) {
            if (counting)
                return;                          // v1.1.8.6: 回扫走 noteResidual，不再强转样本
            if (longN == longOff.length) {
                longOff = java.util.Arrays.copyOf(longOff, longN * 2);
                longVal = java.util.Arrays.copyOf(longVal, longN * 2);
            }
            longOff[longN] = off;
            longVal[longN] = val;
            longN++;
        }

        /** v1.1.8.6: 回扫命中一次窗口内 id（值是直连模式里解出来的真实 id） */
        void noteResidual(int val) {
            record(val);
        }

        boolean isEmpty() {
            return varN == 0 && longN == 0;
        }

        void apply(byte[] b) {
            for (int i = 0; i < varN; i++)
                writeVarIntAt(b, varOff[i], varLen[i], varVal[i]);
            for (int i = 0; i < longN; i++)
                writeLongBE(b, (int) longOff[i], longVal[i]);
        }
    }

    private static void writeVarIntAt(byte[] b, int at, int len, int value) {
        int v = value;
        for (int i = 0; i < len; i++) {
            int part = v & 0x7F;
            v >>>= 7;
            b[at + i] = (byte) ((i == len - 1) ? part : (part | 0x80));
        }
    }

    private static long readLongBE(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++)
            v = (v << 8) | (b[off + i] & 0xFFL);
        return v;
    }

    private static void writeLongBE(byte[] b, int off, long v) {
        for (int i = 7; i >= 0; i--) {
            b[off + i] = (byte) (v & 0xFF);
            v >>>= 8;
        }
    }

    private static final class Cur {
        final byte[] b;
        int pos;
        final int end;

        Cur(byte[] b, int start, int end) {
            this.b = b;
            this.pos = start;
            this.end = end;
        }

        void skip(int n) {
            if (n < 0 || pos + n > end)
                throw new IllegalArgumentException("skip " + n + " beyond " + end + " @" + pos);
            pos += n;
        }

        int u8() {
            if (pos + 1 > end)
                throw new IllegalArgumentException("u8 eof @" + pos);
            return b[pos++] & 0xFF;
        }

        int varint() {
            int at = pos;
            int len = varintLength(at);
            int v = varintAt(at, len);
            pos = at + len;
            return v;
        }

        int varintLength(int at) {
            int len = 1;
            while (true) {
                if (at + len - 1 >= end)
                    throw new IllegalArgumentException("varint eof @" + (at + len - 1));
                if ((b[at + len - 1] & 0x80) == 0)
                    return len;
                if (len > 5)
                    throw new IllegalArgumentException("varint too long @" + at);
                len++;
            }
        }

        int varintAt(int at, int len) {
            int v = 0;
            for (int i = 0; i < len; i++)
                v |= (b[at + i] & 0x7F) << (7 * i);
            return v;
        }
    }

    // ============================================================
    // v1.1.9.4: 增量方块更新包（block_update / section_blocks_update）
    // 里的自定义方块 state id 等长改写。
    //
    // 1.21.11(774) 实测结构（client-1.21.11-official.jar 反汇编确证）：
    //   ClientboundBlockUpdatePacket
    //       BlockPos.readBlockPos -> ByteBuf.readLong（定长 8 字节）
    //       + VarInt stateId
    //   ClientboundSectionBlocksUpdatePacket
    //       SectionPos（ByteBufCodecs.LONG，定长 8 字节）
    //       + VarInt count
    //       + count × VarLong v，其中 pos = (short)(v & 0xFFF)，
    //         stateId = (int)(v >>> 12)
    //
    // 只要 stateId 落在 [CUSTOM_MIN, CUSTOM_MAX]，就按**原字节长度**重写
    // （末字节之外的每一字节都置延续位）。Netty 的 readVarInt/readVarLong
    // 接受这种非最短编码，所以包长与后续字段偏移都不变，不会破坏结构。
    // 任一步校验不过（越界 / count 异常 / 结尾不对齐）→ 整包放弃原样透传。
    // ============================================================
    private static final java.util.concurrent.atomic.AtomicLong blkPkts =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong blkIds =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong blkSkip =
            new java.util.concurrent.atomic.AtomicLong();

    /** 对外入口：命中返回 true 表示包体已被就地改写 */
    public static boolean remapBlockUpdates(String tn, byte[] b) {
        if (tn == null || b == null || b.length < 9)
            return false;
        int ph = placeholder();
        if (ph < 0)
            return false;
        boolean section = tn.contains("SectionBlocksUpdate") || tn.contains("section_blocks_update");
        boolean single = !section && (tn.contains("BlockUpdate") || tn.contains("block_update")
                || tn.contains("block_change"));
        try {
            if (section)
                return remapSectionBlocks(b, ph);
            if (single)
                return remapSingleBlock(b, ph);
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("blockremap: 解析异常，原样透传: " + t);
        }
        return false;
    }

    /** 单块：8 字节 BlockPos + VarInt stateId，必须正好填满包体 */
    private static boolean remapSingleBlock(byte[] b, int ph) {
        int[] r = readVarInt(b, 8, 5);
        if (r == null || r[1] != b.length)
            return false;
        blkPkts.incrementAndGet();
        int id = r[0];
        if (id < CUSTOM_MIN || id > CUSTOM_MAX)
            return false;
        if (keepForMixin(id))
            return false;          // 注册过的保留原 id，由 byId 钩子映射
        int len = r[1] - 8;
        if (!canEncode(ph, len)) {
            blkSkip.incrementAndGet();
            return false;
        }
        writeVarIntAt(b, 8, len, ph);
        blkIds.incrementAndGet();
        return true;
    }

    /** 批量：8 字节 SectionPos + VarInt count + count × VarLong */
    private static boolean remapSectionBlocks(byte[] b, int ph) {
        int[] c = readVarInt(b, 8, 5);
        if (c == null)
            return false;
        int count = c[0];
        int p = c[1];
        if (count <= 0 || count > 4096)
            return false;

        int[] at = new int[count];
        int[] len = new int[count];
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            int start = p;
            long v = 0;
            int shift = 0;
            while (true) {
                if (p >= b.length || shift > 63)
                    return false;
                int ch = b[p++] & 0xFF;
                v |= ((long) (ch & 0x7F)) << shift;
                if ((ch & 0x80) == 0)
                    break;
                shift += 7;
            }
            at[i] = start;
            len[i] = p - start;
            if (len[i] > 10)
                return false;
            ids[i] = (int) (v >>> 12);
        }
        if (p != b.length)
            return false;          // 必须正好走到包尾，否则结构判断有误

        blkPkts.incrementAndGet();
        boolean changed = false;
        for (int i = 0; i < count; i++) {
            if (ids[i] < CUSTOM_MIN || ids[i] > CUSTOM_MAX)
                continue;
            if (keepForMixin(ids[i]))
                continue;          // 注册过的保留原 id，由 byId 钩子映射
            if (!canEncode(ph, len[i])) {
                blkSkip.incrementAndGet();
                continue;
            }
            long low = readVarLongAt(b, at[i], len[i]) & 0xFFFL;   // 保留区块内坐标
            writeVarLongAt(b, at[i], len[i], low | ((long) ph << 12));
            blkIds.incrementAndGet();
            changed = true;
        }
        return changed;
    }

    /** 读 VarInt；越界 / 超过 maxBytes 返回 null，返回 {value, nextOffset} */
    private static int[] readVarInt(byte[] b, int off, int maxBytes) {
        int v = 0, shift = 0, i = off;
        for (int n = 0; n < maxBytes; n++) {
            if (i >= b.length)
                return null;
            int ch = b[i++] & 0xFF;
            v |= (ch & 0x7F) << shift;
            if ((ch & 0x80) == 0)
                return new int[]{v, i};
            shift += 7;
            if (shift > 28)
                return null;
        }
        return null;
    }

    /** value 能否用 len 字节的非最短 varint 表示 */
    private static boolean canEncode(int value, int len) {
        if (len <= 0 || len > 5)
            return false;
        if (len >= 5)
            return true;
        return (value >>> (7 * len)) == 0;
    }

    private static long readVarLongAt(byte[] b, int at, int len) {
        long v = 0;
        int shift = 0;
        for (int i = 0; i < len; i++) {
            v |= ((long) (b[at + i] & 0x7F)) << shift;
            shift += 7;
        }
        return v;
    }

    private static void writeVarLongAt(byte[] b, int at, int len, long value) {
        long v = value;
        for (int i = 0; i < len; i++) {
            int part = (int) (v & 0x7F);
            v >>>= 7;
            b[at + i] = (byte) ((i == len - 1) ? part : (part | 0x80));
        }
    }

}
