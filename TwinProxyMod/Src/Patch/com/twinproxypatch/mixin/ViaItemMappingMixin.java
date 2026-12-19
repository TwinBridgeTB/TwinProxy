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
                int n = HITS.incrementAndGet();
                if (n <= 40)
                    PatchLog.info("itemmap: 未知物品 id=" + id + " 第" + n + "次");
                if (n % 200 == 0)
                    PatchLog.info("itemmap: 未知物品累计 " + n + "，id 分布 " + UNKNOWN);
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