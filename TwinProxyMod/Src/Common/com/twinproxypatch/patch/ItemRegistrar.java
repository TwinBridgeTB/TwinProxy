package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/* 资源包 items/*.json 里定义、但客户端没有对应 Item 的那些（枪 / 刷怪蛋 / 作物 / 酒）。
   BlockRegistrar 只给方块配了 BlockItem，这些纯物品一个都没注册，服务端下发过来
   客户端找不到 id 就是 missing —— 手持和物品栏里那个紫黑棋盘。
   这里补注册成普通 Item，模型走资源包已有的 items 定义。 */
public final class ItemRegistrar {

    private static final String RP_ROOT = "resourcepacks/bedrock-loader-resource/assets";

    /** 注册顺序，下标即"第几个纯物品"，配合 dump 对 id */
    private static final List<String> ORDER = new ArrayList<>();
    private static volatile int registered;
    private static volatile boolean done;
    private static volatile boolean failed;

    private ItemRegistrar() {
    }

    public static int registered() {
        return registered;
    }

    public static List<String> order() {
        return ORDER;
    }

    /** 按 (A 端 id - 起点) 取第 i 个纯物品名，越界返回 null */
    public static String nameAt(int i) {
        if (i < 0 || i >= ORDER.size())
            return null;
        return ORDER.get(i);
    }

    static void registerMissing(BlockRegistrar.ItemCtx ctx, Method idOf, Method register, Method createKey) {
        if (done || failed || ctx == null || !ctx.ready)
            return;
        synchronized (ItemRegistrar.class) {
            if (done || failed)
                return;
            try {
                if (ctx.itemCtor == null) {
                    failed = true;
                    PatchLog.warn("itempure: Item 构造器不可用，跳过纯物品注册");
                    return;
                }
                Path root = Paths.get(RP_ROOT);
                if (!Files.isDirectory(root)) {
                    failed = true;
                    PatchLog.warn("itempure: 未找到 " + root.toAbsolutePath() + "，纯物品不注册");
                    return;
                }
                // 资源包加载按命名空间 + 文件名字母序，这里同样顺序注册，方便和服务端 id 对表
                Set<String> names = new TreeSet<>();
                try (Stream<Path> nss = Files.list(root)) {
                    for (Path ns : (Iterable<Path>) nss::iterator) {
                        Path items = ns.resolve("items");
                        if (!Files.isDirectory(items))
                            continue;
                        String namespace = ns.getFileName().toString();
                        try (Stream<Path> fs = Files.list(items)) {
                            for (Path f : (Iterable<Path>) fs::iterator) {
                                String fn = f.getFileName().toString();
                                if (!fn.endsWith(".json"))
                                    continue;
                                names.add(namespace + ":" + fn.substring(0, fn.length() - 5));
                            }
                        }
                    }
                }

                Method get = findGet(ctx.registry, idOf);
                int ok = 0, skip = 0, bad = 0;
                Path dumpPath = Paths.get("config", "twinproxy", "item_registry_dump.txt");
                Set<String> dump = new LinkedHashSet<>();
                for (String name : names) {
                    // 已经有 Item（原版 / 方块物品）就不碰
                    if (get != null) {
                        try {
                            Object rid0 = idOf.invoke(null, name);
                            if (get.invoke(ctx.registry, rid0) != null) {
                                skip++;
                                continue;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        Object rid = idOf.invoke(null, name);
                        Object settings = ctx.newSettings();
                        Object key = createKey.invoke(null, ctx.regKey, rid);
                        if (ctx.setRegistryKey != null && key != null)
                            ctx.setRegistryKey.invoke(settings, key);
                        Object item = ctx.itemCtor.newInstance(settings);
                        Object reg = register.invoke(null, ctx.registry, rid, item);
                        if (reg == null) {
                            bad++;
                            continue;
                        }
                        ORDER.add(name);
                        ok++;
                        int cid = clientId(ctx.registry, reg);
                        dump.add(cid + "\t" + name);
                    } catch (Throwable t) {
                        bad++;
                        if (bad <= 3) {
                            Throwable root2 = t;
                            while (root2 instanceof java.lang.reflect.InvocationTargetException
                                    && root2.getCause() != null)
                                root2 = root2.getCause();
                            PatchLog.warn("itempure: 注册 " + name + " 失败: " + root2);
                        }
                    }
                }
                registered = ok;
                done = true;
                PatchLog.info("itempure: 已注册 " + ok + " 个纯物品（已存在跳过 " + skip + "，失败 "
                        + bad + "），ITEM 表大小 -> " + ctx.sizeAfter());
                try {
                    Path parent = dumpPath.getParent();
                    if (parent != null && !Files.isDirectory(parent))
                        Files.createDirectories(parent);
                    Files.write(dumpPath, dump, StandardCharsets.UTF_8);
                    PatchLog.info("itempure: id 表已写 " + dumpPath.toAbsolutePath() + "（" + dump.size() + " 行）");
                } catch (Throwable t) {
                    PatchLog.warn("itempure: id 表写入失败 " + t);
                }
            } catch (Throwable t) {
                failed = true;
                PatchLog.warn("itempure: 初始化失败 " + t);
            }
        }
    }

    private static Method findGet(Object registry, Method idOf) {
        try {
            Class<?> idCls = Class.forName("net.minecraft.class_2960");
            Object probe = idOf.invoke(null, "minecraft:stone");
            for (Method m : registry.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || p[0] != idCls || m.getReturnType() != Object.class)
                    continue;
                try {
                    if (m.invoke(registry, probe) != null)
                        return m;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int clientId(Object registry, Object item) {
        try {
            for (Method m : registry.getClass().getMethods()) {
                if (m.getParameterCount() != 1 || m.getReturnType() != int.class)
                    continue;
                if (m.getName().equals("method_10206") || m.getName().toLowerCase().contains("getid")) {
                    Object v = m.invoke(registry, item);
                    if (v instanceof Integer)
                        return (Integer) v;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }
}
