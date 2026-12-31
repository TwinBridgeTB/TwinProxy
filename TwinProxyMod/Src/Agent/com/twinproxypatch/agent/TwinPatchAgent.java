package com.twinproxypatch.agent;

import com.twinproxypatch.policy.McMapper;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

// ==================== TwinPatchAgent.java ====================
public final class TwinPatchAgent {

    private static final String[] TARGETS = {
        "net.minecraft.class_2535",
        "net.minecraft.class_9136",
        "net.minecraft.class_2543",
        "net.minecraft.class_8674",
        "net.minecraft.class_419",
        "net.minecraft.class_310",
        "net.minecraft.class_8711"
    };

    private static volatile boolean installed = false;
    private static volatile long injectTime = 0;  // v1.5.0 注入时间戳（诊断用）

    private TwinPatchAgent() {
    }

    public static long uptimeMillis() {
        return injectTime == 0 ? 0 : System.currentTimeMillis() - injectTime;
    }

    /** Patch 是核心前置，缺它就明确报错，不要静默失效 */
    private static boolean patchPresent() {
        try {
            Class.forName("com.twinproxypatch.TwinProxyPatch", false,
                    TwinPatchAgent.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void checkPatchAsync() {
        Thread t = new Thread(() -> {
            for (int i = 0; i < 40; i++) {
                if (patchPresent())
                    return;
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    return;
                }
            }
            System.err.println("[TwinProxyAgent] 缺少前置依赖: TwinProxyPatch 未加载，协议与渲染都不会生效");
            System.out.println("[TwinProxyAgent] 缺少前置依赖: TwinProxyPatch 未加载，协议与渲染都不会生效");
        }, "TwinProxyAgent-Precheck");
        t.setDaemon(true);
        t.start();
    }

    public static void premain(String args, Instrumentation inst) {
        warm();
        checkPatchAsync();
        try {
            if (!installed) {
                // v1.0.8.1: 必须 canRetransform=true,否则同一 JVM 后续 agentmain 调
                // retransformClasses 会因"没有可 retransform 的 transformer"而全部失败。
                // Manifest 已声明 Can-Retransform-Classes: true，premain 注册保持一致。
                inst.addTransformer(new AgentTransformer(), true);
                installed = true;
            }
            System.out.println("[TwinProxyAgent] premain registered, transformer active (canRetransform)");
            // v1.5.0: Agent 加载同样初始化配置/日志并弹出控制面板（与 Fabric 版一致）
            try {
                com.twinproxypatch.PatchConfig.load();
                com.twinproxypatch.PatchLog.init(
                        com.twinproxypatch.PatchConfig.CURRENT != null
                                ? com.twinproxypatch.PatchConfig.CURRENT.log.path : null);
                // v1.2.3.4: agent 侧与 Fabric mod 是两套独立的 PatchCore 静态量；
                // 声明归属，让 mod 在场时由 mod 负责断线重连（否则两边各连一次、各扣一次次数）
                com.twinproxypatch.PatchCore.setOwner("agent");
                com.twinproxypatch.PatchLog.info("【入口】TwinProxyPatch Agent v"
                        + com.twinproxypatch.TwinProxyPatch.runtimeVersion() + " premain");
                if (com.twinproxypatch.PatchConfig.CURRENT != null
                        && com.twinproxypatch.PatchConfig.CURRENT.gui != null
                        && com.twinproxypatch.PatchConfig.CURRENT.gui.autoShow) {
                    // v1.0.8.5: premain 阶段 MC 类未加载，直接 open() 会 NoClassDefFoundError(class_2561)。
                    // 改为标记 pending，由 AgentTransformer 变换 Minecraft 主类(class_310)后打开。
                    com.twinproxypatch.PatchGui.markPendingOpen();
                }
            } catch (Throwable t) {
                System.out.println("[TwinProxyAgent] premain GUI init skipped: " + t);
            }
        } catch (Throwable t) {
            System.out.println("[TwinProxyAgent] premain failed: " + t);
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        warm();
        if (!patchPresent()) {
            String m = "[TwinProxyAgent] 缺少前置依赖: TwinProxyPatch 未加载，拒绝注入";
            System.err.println(m);
            System.out.println(m);
            return;
        }
        try {
            if (!installed) {
                inst.addTransformer(new AgentTransformer(), true);
                installed = true;
                System.out.println("[TwinProxyAgent] agentmain: transformer registered (retransform)");
            } else {
                System.out.println("[TwinProxyAgent] agentmain: transformer already installed");
            }
            if (injectTime == 0) injectTime = System.currentTimeMillis();
            // v1.1.0.5: 热附加入口同样初始化配置/日志（与 premain 一致）,
            // 不存在则自动生成、损坏则修复写回，并读取最新配置
            try {
                com.twinproxypatch.PatchConfig.load();
                com.twinproxypatch.PatchLog.init(
                        com.twinproxypatch.PatchConfig.CURRENT != null
                                ? com.twinproxypatch.PatchConfig.CURRENT.log.path : null);
                // v1.2.3.4: agent 侧与 Fabric mod 是两套独立的 PatchCore 静态量；
                // 声明归属，让 mod 在场时由 mod 负责断线重连（否则两边各连一次、各扣一次次数）
                com.twinproxypatch.PatchCore.setOwner("agent");
                com.twinproxypatch.PatchLog.info("【入口】TwinProxyPatch Agent v"
                        + com.twinproxypatch.TwinProxyPatch.runtimeVersion() + " agentmain");
            } catch (Throwable t) {
                System.out.println("[TwinProxyAgent] agentmain config init skipped: " + t);
            }
            List<Class<?>> targets = new ArrayList<>();
            List<String> notLoaded = new ArrayList<>();
            for (String t : TARGETS) {
                targets.add(null);
            }
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String n = c.getName();
                for (int i = 0; i < TARGETS.length; i++) {
                    if (TARGETS[i].equals(n)) {
                        targets.set(i, c);
                        break;
                    }
                }
            }
            int done = 0;
            List<Class<?>> failed = new ArrayList<>();
            for (int i = 0; i < targets.size(); i++) {
                Class<?> c = targets.get(i);
                if (c == null) {
                    notLoaded.add(TARGETS[i]);
                    continue;
                }
                try {
                    inst.retransformClasses(c);
                    done++;
                    System.out.println("[TwinProxyAgent] retransformed " + c.getName());
                } catch (Throwable t) {
                    failed.add(c);
                    System.out.println("[TwinProxyAgent] retransform " + c.getName()
                            + " failed(" + t.getClass().getSimpleName() + "): " + t.getMessage());
                }
            }
            // v1.0.8.1: 对首次失败的类延迟 2 秒重试一次（类可能正被 JIT/使用中，瞬时失败可恢复）
            if (!failed.isEmpty()) {
                System.out.println("[TwinProxyAgent] retrying " + failed.size() + " failed class(es) in 2s...");
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ignored) {
                }
                for (Class<?> c : failed) {
                    try {
                        inst.retransformClasses(c);
                        done++;
                        System.out.println("[TwinProxyAgent] retransform(retry) OK " + c.getName());
                    } catch (Throwable t) {
                        System.out.println("[TwinProxyAgent] retransform(retry) " + c.getName()
                                + " failed(" + t.getClass().getSimpleName() + "): " + t.getMessage());
                    }
                }
            }
            System.out.println("[TwinProxyAgent] agentmain done: " + done + "/" + TARGETS.length
                    + " retransformed"
                    + (notLoaded.isEmpty() ? "" : ", not-loaded classes will be transformed on load"));
            // v1.4.1: 诊断统计,transform 成功数/最近错误，帮助判断热注入是否真正生效
            System.out.println("[TwinProxyAgent] transformer stats: " + AgentTransformer.getStats());
            // v1.0.8.6: attach 热更新通道,同步触发一次策略插件重载（hotload 目录）
            try {
                System.out.println("[TwinProxyAgent] hotreload: " + com.twinproxypatch.hotreload.StrategyGateway.reload());
            } catch (Throwable t) {
                System.out.println("[TwinProxyAgent] hotreload trigger failed: " + t);
            }
        } catch (Throwable t) {
            System.out.println("[TwinProxyAgent] agentmain failed: " + t);
        }
    }

    private static void warm() {
        try {
            Class.forName("com.twinproxypatch.agent.TpxA", true, TwinPatchAgent.class.getClassLoader());
        } catch (Throwable t) {
            // 预加载失败不致命,字符串解密类会在首次使用时懒加载
            System.out.println("[TwinProxyAgent] warm failed: " + t);
        }
    }
}

