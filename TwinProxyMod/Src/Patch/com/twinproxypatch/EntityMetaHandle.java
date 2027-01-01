package com.twinproxypatch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicLong;

/* v1.3.6.8: SynchedEntityData.method_12785 是 private，mixin 里访问不到，
   只能走 MethodHandle 把它抓出来调用。失败一次就锁存，别每条元数据都重试。 */
public final class EntityMetaHandle {

    private static final AtomicLong SKIPPED = new AtomicLong();
    private static final AtomicLong OOB = new AtomicLong();
    private static final AtomicLong REMAP = new AtomicLong();
    private static volatile MethodHandle assign;
    private static volatile boolean broken;

    public static MethodHandle assign() throws Throwable {
        MethodHandle h = assign;
        if (h != null) return h;
        if (broken) throw new IllegalStateException("entitymeta: handle unavailable");
        synchronized (EntityMetaHandle.class) {
            if (assign == null) {
                try {
                    MethodHandles.Lookup lk = MethodHandles.privateLookupIn(
                            net.minecraft.class_2945.class, MethodHandles.lookup());
                    assign = lk.findVirtual(net.minecraft.class_2945.class, "method_12785",
                            MethodType.methodType(void.class,
                                    net.minecraft.class_2945.class_2946.class,
                                    net.minecraft.class_2945.class_7834.class));
                } catch (Throwable t) {
                    broken = true;
                    PatchLog.warn("[entitymeta] 抓不到 method_12785：" + t);
                    throw t;
                }
            }
            return assign;
        }
    }

    /* A 端 1.21.8 和 B 端 1.21.11 的元数据索引不是一个体系（盔甲架 16 号 A 端是 Byte、
       B 端是 Vec3），这类条目一条都别留，但也别让它把整个连接判成网络协议错误。 */
    public static void skip(Throwable t) {
        long n = SKIPPED.incrementAndGet();
        PatchCore.ENTITY_META_SKIPPED.incrementAndGet();   // v1.3.7.0: 汇总走 PatchCore，Agent 也能编过
        if (n <= 20 || n % 200 == 0) {
            String m = t.getMessage();
            PatchLog.warn("[entitymeta] 丢弃类型不符的元数据条目 #" + n + "："
                    + (m == null ? t.getClass().getName() : m));
        }
    }

    public static long skipped() {
        return SKIPPED.get();
    }

    /* v1.3.7.1: A 端实体多出来的槽位（例如 9 号，B 端该实体只有 9 个槽位 0..8）在
       method_12779 入口取槽位定义时就数组越界，走不到 assignValue，得单独计。 */
    public static void skipOutOfRange(int id, int size) {
        long n = OOB.incrementAndGet();
        PatchCore.ENTITY_META_SKIPPED.incrementAndGet();
        if (n <= 20 || n % 200 == 0) {
            PatchLog.warn("[entitymeta] 丢弃越界槽位 #" + n + "：id=" + id
                    + " 超出本版本槽位数 " + size);
        }
    }

    /* v1.3.7.2: 盔甲架标志位按 A 端 16 号 Byte 搬到 B 端 field_7107，避免称号盔甲架现形。 */
    public static void remapped(byte flags) {
        long n = REMAP.incrementAndGet();
        if (n <= 5 || n % 200 == 0) {
            PatchLog.warn("[entitymeta] 盔甲架标志位改映射 #" + n + "：flags=0x"
                    + Integer.toHexString(flags & 0xFF));
        }
    }
}
