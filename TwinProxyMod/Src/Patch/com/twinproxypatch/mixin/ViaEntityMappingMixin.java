package com.twinproxypatch.mixin;

import com.twinproxypatch.PatchLog;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 服务端自定义实体 151..213 不在 Via 的映射表里，getNewId 返回 -1 会让 spawn 包被丢弃，
// 这里拦一层改判成 pig，保证实体能出来
@Mixin(targets = "com.viaversion.viaversion.api.data.MappingDataBase")
public abstract class ViaEntityMappingMixin {

    private static final int CUSTOM_MIN = 151;
    private static final int CUSTOM_MAX = 213;

    private static volatile int pigOldId = -1;
    private static final Map<Object, Object> CACHE =
            Collections.synchronizedMap(new IdentityHashMap<Object, Object>());

    @Inject(method = "getEntityMappings", at = @At("RETURN"), cancellable = true)
    private void twinproxy$wrapEntityMappings(CallbackInfoReturnable<Object> cir) {
        try {
            Object orig = cir.getReturnValue();
            if (orig == null || Proxy.isProxyClass(orig.getClass())) {
                return;
            }
            Object cached = CACHE.get(orig);
            if (cached != null) {
                cir.setReturnValue(cached);
                return;
            }
            Class<?> iface = Class.forName("com.viaversion.viaversion.api.data.FullMappings");
            Object proxy = Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    new EntityFixHandler(orig));
            CACHE.put(orig, proxy);
            cir.setReturnValue(proxy);
            PatchLog.info("entitymap: 接管 " + CUSTOM_MIN + ".." + CUSTOM_MAX + " -> pig");
        } catch (Throwable t) {
            PatchLog.warn("entitymap: 包装失败 " + t);
        }
    }

    private static int pigOldId() {
        int v = pigOldId;
        if (v >= 0) {
            return v;
        }
        int id = vanillaOldId("PIG");
        pigOldId = id;
        return id;
    }

    // 取某个原版实体在 1.21.8 协议里的 id，用于借用它的类型
    private static int vanillaOldId(String upperName) {
        if (upperName == null) return -1;
        try {
            Class<?> c = Class.forName("com.viaversion.viaversion.api.minecraft.entities.EntityTypes1_21_5");
            Object entity = null;
            for (Object constant : c.getEnumConstants()) {
                if (constant.toString().equalsIgnoreCase(upperName)) {
                    entity = constant;
                    break;
                }
            }
            if (entity == null) {
                entity = Enum.valueOf((Class) c, upperName);
            }
            return (Integer) entity.getClass().getMethod("getId").invoke(entity);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static final class EntityFixHandler implements InvocationHandler {

        private final Object delegate;
        // v1.2.8.9: 每个自定义实体 spawn 都要查一次映射。原来每次都 Class.forName
        // 加遍历全部枚举再加反射调 getId，实体一多就是纯浪费。
        // handler 是按 delegate 实例化的，缓存放这里不会串。
        private final Map<Integer, Integer> fixed = new java.util.HashMap<Integer, Integer>();

        EntityFixHandler(Object delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                if ("getNewId".equals(method.getName())
                        && args != null && args.length == 1 && args[0] instanceof Integer) {
                    int id = (Integer) args[0];
                    if (id >= CUSTOM_MIN && id <= CUSTOM_MAX) {
                        Integer cached = fixed.get(id);
                        if (cached != null) {
                            return cached;
                        }
                        int host = vanillaOldId(
                                com.twinproxypatch.GeoEntityMap.typeNameForOldId(id));
                        if (host < 0) {
                            host = pigOldId();
                        }
                        if (host >= 0) {
                            Object r = method.invoke(delegate, host);
                            if (r instanceof Integer) {
                                fixed.put(id, (Integer) r);
                            }
                            return r;
                        }
                    }
                }
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}