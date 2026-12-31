package com.twinproxypatch.agent;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public final class Transformed {

    private static volatile Class<?> hook;
    private static volatile ClassLoader hookLoader;
    // v1.0.8.1: 缓存 Method 引用,原来每次 invoke 都 getMethod 反射查找，
    // decode/decodeOuter 是每包热点调用，getMethod 每包一次会拖慢转发。
    private static volatile Method[] hookMethods;
    // v1.1.2.9: Hook 加载失败后（ProGuard 改名/资源缺失）不再每个 tick 重试
    private static volatile boolean hookFailed;
    // v1.0.9.4: 注入清单改为"全量类名",Fabric 1.21.8 的 Knot 类加载器有
    // classPathGroups 白名单，agent jar 不在其中，Hook 链上任何未被手动注入的
    // com.twinproxypatch.* 类（StringDecrypt/McMapper/StrategyGateway 等）都会
    // 在链接时报 "hasn't been exposed to the game" / NoClassDefFoundError。
    // 因此一次性注入 jar 内全部业务类（含内部类），保证 Knot 侧链接全命中。
    // 下面是 agent jar 内 com.twinproxypatch 全部业务类（不含 agent/ 实现类）。
    private static final String[] DEFINE_LIST = {
        // v1.3.2.5: 解密类必须用 agent 私有名。
        //   原先是 com.twinproxypatch.StringDecrypt，与 Patch/Renderer 两个 jar 同名，
        //   但三方表内容不同；先入场的 Patch 那份先被加载，agent 侧按自己的 index
        //   查别人的表，off 累加错位 → Index 189 out of bounds for length 189。
        "com.twinproxypatch.agent.TpxA",
        // v1.3.5.5: ModUiUplink 也要登记。Hook 会直接调它的 isNativeForward/noteSwallowed，
        // D 那边也用 mcLoader 去 LoadClass 它。原先靠 Knot 委派到 system classpath 才拿到，
        // 一旦注入方式变化（agent jar 不在 system classpath）就是 NoClassDefFoundError，
        // 表现是上行拦截静默失效。这里显式 define 一份，两边必然是同一个副本、static 共享。
        "com.twinproxypatch.agent.ModUiUplink",
        "com.twinproxypatch.PatchLog",
        "com.twinproxypatch.PatchConfig",
        "com.twinproxypatch.PatchConfig$ChineseConfig",
        "com.twinproxypatch.PatchConfig$DropConfig",
        "com.twinproxypatch.PatchConfig$GuiConfig",
        "com.twinproxypatch.PatchConfig$LogConfig",
        "com.twinproxypatch.PatchConfig$NeteaseConfig",
        // v1.1.5.4: 新增配置内部类必须同步登记到这里，否则 PatchConfig 反序列化时
        // 会抛 NoClassDefFoundError: PatchConfig$PacketIdRewriteConfig，
        // 表现为配置热重载每 2 秒刷一条 WARN、面板读配置全挂（v1.1.5.3 实测）。
        "com.twinproxypatch.PatchConfig$PacketIdRewriteConfig",
        "com.twinproxypatch.PatchConfig$PolicyConfig",
        "com.twinproxypatch.PatchConfig$ProtocolConfig",
        "com.twinproxypatch.PatchConfig$ReconnectConfig",
        "com.twinproxypatch.PatchConfig$RuleSetAdapter",
        "com.twinproxypatch.PatchConfig$ToleranceConfig",
        "com.twinproxypatch.Translation",
        "com.twinproxypatch.ViaErrorTolerance",
        "com.twinproxypatch.PatchCore",
        "com.twinproxypatch.TwinProxyPatch",
        "com.twinproxypatch.PatchGui",
        "com.twinproxypatch.PatchGui$1",
        "com.twinproxypatch.ExitPacketTracker",
        "com.twinproxypatch.NoopBridge",
        "com.twinproxypatch.NoopBridge$1",
        "com.twinproxypatch.handler.IdRewriteHandler",
        "com.twinproxypatch.hotreload.DefaultStrategy",
        "com.twinproxypatch.hotreload.HotReloadDaemon",
        "com.twinproxypatch.hotreload.PatchStrategy",
        "com.twinproxypatch.hotreload.StrategyGateway",
        "com.twinproxypatch.hotreload.StrategyLoader",
        "com.twinproxypatch.policy.McMapper",
        "com.twinproxypatch.policy.PacketFilterAction",
        "com.twinproxypatch.policy.PacketFilterCondition",
        "com.twinproxypatch.policy.PacketFilterConditionType",
        "com.twinproxypatch.policy.PacketFilterRule",
        "com.twinproxypatch.policy.PacketFilterRuleSet",
        "com.twinproxypatch.policy.PacketIdCondition",
        "com.twinproxypatch.policy.TypeNameCondition",
        "com.twinproxypatch.policy.VersionUtil",
        "com.twinproxypatch.agent.TwinProxyViaGuard",
        "com.twinproxypatch.agent.Hook$1",
        "com.twinproxypatch.agent.Hook"
    };

    private static final int M_TICK = 0, M_PIPELINE = 1, M_DECODE = 2, M_DECODE_OUTER = 3,
            M_REG = 4, M_TAGS = 5, M_DISC = 6;
    private static final String[] M_NAMES = {
        "onTick", "onPipeline", "decode", "decodeOuter",
        "handleRegistryData", "handleUpdateTags", "onDisconnectedInit"
    };
    private static final Class<?>[] C0 = new Class<?>[0];
    private static final Class<?>[] C1 = {Object.class};
    private static final Class<?>[] C2 = {Object.class, Object.class};
    private static final Class<?>[] C4 = {Object.class, Object.class, Object.class, Object.class};
    private static final Class<?>[][] M_SIGS = {C1, C2, C2, C4, C2, C2, C1};

    private Transformed() {
    }

    private static Class<?> hookOf(ClassLoader cl) {
        if (hookFailed && hookLoader == cl) {
            return null;
        }
        if (hook != null && hookLoader == cl && hookMethods != null) {
            return hook;
        }
        synchronized (Transformed.class) {
            if (hookFailed && hookLoader == cl) {
                return null;
            }
            if (hook != null && hookLoader == cl && hookMethods != null) {
                return hook;
            }
            hookLoader = cl;
            for (String name : DEFINE_LIST) {
                define(cl, name);
            }
            try {
                hook = Class.forName("com.twinproxypatch.agent.Hook", true, cl);
                Method[] ms = new Method[M_NAMES.length];
                for (int i = 0; i < M_NAMES.length; i++) {
                    try {
                        ms[i] = hook.getMethod(M_NAMES[i], M_SIGS[i]);
                    } catch (Throwable t) {
                        log("method lookup " + M_NAMES[i] + " failed: " + t);
                    }
                }
                hookMethods = ms;
                // v1.1.5.9: 成功加载后必须清掉旧失败标记。原先只有 hookFailed=true
                // 没有复位，换到另一个 ClassLoader 时首次能成功、下一次调用又被
                // 顶部 "hookFailed && hookLoader==cl" 拦成 null，hook 静默失效。
                hookFailed = false;
            } catch (Throwable t) {
                log("hook load failed: " + t);
                // 加载失败后不再每 tick 重试，否则一次登录会刷出几千条日志
                hookFailed = true;
            }
            return hook;
        }
    }

    private static void define(ClassLoader cl, String name) {
        try {
            Class.forName(name, false, cl);
            return;
        } catch (Throwable t) {
            // 类未加载,继续走资源路径手动 define（预期分支，不打印，
            // 否则一次登录会把 DEFINE_LIST 里十几个类名各刷一遍）
        }
        try {
            String path = name.replace('.', '/') + ".class";
            try (InputStream in = Transformed.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    log("resource missing: " + path);
                    return;
                }
                byte[] bytes = in.readAllBytes();
                Method def = ClassLoader.class.getDeclaredMethod("defineClass", String.class, byte[].class, int.class, int.class);
                def.setAccessible(true);
                def.invoke(cl, name, bytes, 0, bytes.length);
            }
        } catch (Throwable t) {
            log("define " + name + " failed: " + t);
        }
    }

    private static ClassLoader loaderOf(Object o) {
        ClassLoader cl = o != null ? o.getClass().getClassLoader() : null;
        return cl != null ? cl : Transformed.class.getClassLoader();
    }

    private static Object invoke(ClassLoader cl, int idx, Object... args) {
        try {
            hookOf(cl);  // 确保 hookMethods 已初始化
            Method[] ms = hookMethods;
            if (ms == null || ms[idx] == null) {
                // hookFailed 时已在上游记过一次，这里静默，避免每 tick 刷屏
                if (!hookFailed) {
                    log("method " + M_NAMES[idx] + " not cached");
                }
                return null;
            }
            return ms[idx].invoke(null, args);
        } catch (InvocationTargetException ite) {
            Throwable c = ite.getCause();
            if (c instanceof RuntimeException) {
                throw (RuntimeException) c;
            }
            if (c instanceof Error) {
                throw (Error) c;
            }
            throw new RuntimeException(c);
        } catch (Throwable t) {
            log("call " + M_NAMES[idx] + " failed: " + t);
            return null;
        }
    }

    private static void log(String s) {
        try {
            System.out.println("[TwinProxyAgent] " + s);
        } catch (Throwable t) {
            // stdout 都不可用时无法再输出,保持静默
        }
    }

    public static void onTick(Object self) {
        invoke(loaderOf(self), M_TICK, self);
    }

    public static void onPipeline(Object self, Object pipeline) {
        invoke(loaderOf(self), M_PIPELINE, self, pipeline);
    }

    public static Object decode(Object self, Object buf) {
        return invoke(loaderOf(self), M_DECODE, self, buf);
    }

    public static void decodeOuter(Object self, Object ctx, Object buf, Object out) {
        invoke(loaderOf(self), M_DECODE_OUTER, self, ctx, buf, out);
    }

    public static void handleRegistryData(Object self, Object packet) {
        invoke(loaderOf(self), M_REG, self, packet);
    }

    public static void handleUpdateTags(Object self, Object packet) {
        invoke(loaderOf(self), M_TAGS, self, packet);
    }

    public static void onDisconnectedInit(Object self) {
        invoke(loaderOf(self), M_DISC, self);
    }
}
