package com.twinproxypatch.mixin;

import com.twinproxypatch.PatchLog;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 服务端自定义物品不在 Via 的 item 映射里，getNewId 返回 -1 后包里落成越界 id，
// 客户端画出来就是洋红黑棋盘。这里统计未知 id 并兜底给一个有贴图的物品。
@Mixin(targets = "com.viaversion.viaversion.api.data.MappingDataBase")
public abstract class ViaItemMappingMixin {

    private static final Map<Object, Object> CACHE =
            Collections.synchronizedMap(new IdentityHashMap<Object, Object>());
    private static final Map<Integer, Integer> UNKNOWN = new ConcurrentHashMap<Integer, Integer>();
    private static final AtomicInteger HITS = new AtomicInteger();
    private static volatile int fallbackNewId = -1;
    /** v1.3.6.0: 实机把未知 id 全落盘，用来定 EC 物品在 A 端的 id 起点 */
    private static final java.util.Set<Integer> SEEN = java.util.Collections.synchronizedSet(new java.util.TreeSet<Integer>());
    private static volatile boolean dumped;

    @Inject(method = "getItemMappings", at = @At("RETURN"), cancellable = true)
    private void twinproxy$wrapItemMappings(CallbackInfoReturnable<Object> cir) {
        try {
            Object orig = cir.getReturnValue();
            if (orig == null || Proxy.isProxyClass(orig.getClass()))
                return;
            Object cached = CACHE.get(orig);
            if (cached != null) {
                cir.setReturnValue(cached);
                return;
            }
            Class<?> iface = Class.forName("com.viaversion.viaversion.api.data.BiMappings");
            Object proxy = Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    new ItemFixHandler(orig));
            CACHE.put(orig, proxy);
            cir.setReturnValue(proxy);
            PatchLog.info("itemmap: 已接管 item 映射，未知 id 会兜底");
        } catch (Throwable t) {
            PatchLog.warn("itemmap: 包装失败 " + t);
        }
    }

    private static int fallback(Object delegate) {
        int v = fallbackNewId;
        if (v > 0)
            return v;
        try {
            v = (Integer) delegate.getClass()
                    .getMethod("getNewId", int.class).invoke(delegate, 1);   // 老 id 1 = stone
        } catch (Throwable t) {
            v = -1;
        }
        if (v <= 0)
            v = 1;
        fallbackNewId = v;
        return v;
    }

    /** 见过的未知 id 落盘，一行一个；配合 ItemRegistrar 的注册顺序就能对出名字 */
    private static void dumpUnknown() {
        try {
            java.util.List<Integer> ids = new java.util.ArrayList<Integer>(SEEN);
            java.util.Collections.sort(ids);
            StringBuilder sb = new StringBuilder();
            sb.append("# 未知物品 id（A 端旧 id），共 ").append(ids.size()).append(" 个\r\n");
            if (!ids.isEmpty()) {
                sb.append("# 范围 ").append(ids.get(0)).append(" .. ").append(ids.get(ids.size() - 1)).append("\r\n");
                sb.append("# 顺序 = 从小到大，和 config/twinproxy/item_registry_dump.txt 的注册顺序对表\r\n");
            }
            for (int v : ids)
                sb.append(v).append("\r\n");
            java.nio.file.Path p = java.nio.file.Paths.get("config", "twinproxy", "unknown_item_ids.txt");
            if (p.getParent() != null)
                java.nio.file.Files.createDirectories(p.getParent());
            java.nio.file.Files.write(p, sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            dumped = true;
        } catch (Throwable ignored) {
        }
    }

    private static final class ItemFixHandler implements InvocationHandler {

        private final Object delegate;

        ItemFixHandler(Object delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("getNewId".equals(method.getName())
                    && args != null && args.length == 1 && args[0] instanceof Integer) {
                int id = (Integer) args[0];
                int r;
                try {
                    r = (Integer) method.invoke(delegate, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
                if (r >= 0)
                    return r;
                Integer old = UNKNOWN.get(id);
                UNKNOWN.put(id, old == null ? 1 : old + 1);
                SEEN.add(id);
                int n = HITS.incrementAndGet();
                if (n <= 40)
                    PatchLog.info("itemmap: 未知物品 id=" + id + " 第" + n + "次");
                if (n % 200 == 0)
                    PatchLog.info("itemmap: 未知物品累计 " + n + "，id 分布 " + UNKNOWN);
                if (!dumped || n % 100 == 0)
                    dumpUnknown();
                return fallback(delegate);
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}