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

final class AgentTransformer implements ClassFileTransformer {

    private static final String T = "com/twinproxypatch/agent/Hook";
    private static final String O = "Ljava/lang/Object;";

    // v1.4.1: transform 统计（供 agentmain 结束与诊断输出）
    private static final java.util.concurrent.atomic.AtomicInteger TRANSFORM_COUNT = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile String LAST_ERROR = "";

    public static String getStats() {
        return "transformed=" + TRANSFORM_COUNT.get() + (LAST_ERROR.isEmpty() ? "" : " lastError=" + LAST_ERROR);
    }

    private static volatile boolean STACK_DUMPED = false;

    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain domain, byte[] bytes) {
        if (className == null || bytes == null) {
            return null;
        }
        try {
            // v1.0.8.5: 类名走 McMapper 映射表（可被 twinproxypatch-mappings.json 覆盖）
            if (McMapper.matches(className, "connection")) {
                byte[] out = editConnection(bytes, loader);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            if (McMapper.matches(className, "decoder")) {
                byte[] out = replaceBody(bytes, loader, McMapper.get("method_decode_body"), "(Lio/netty/buffer/ByteBuf;)Ljava/lang/Object;",
                        new MethodInsnNode(Opcodes.INVOKESTATIC, T, "decode", "(Ljava/lang/Object;" + O + ")" + O, false),
                        Opcodes.ARETURN, 2);
                // v1.1.5.0: 同一次 transform 内追加"上行 A→B"注入；配置关闭时完全不动
                if (out != null && com.twinproxypatch.handler.IdRewriteHandler.outboundEnabled()) {
                    out = injectCodecEncodeIdMap(out, loader);
                }
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            if (McMapper.matches(className, "decoder_outer")) {
                byte[] out = replaceBody(bytes, loader, McMapper.get("method_decoder_decode"), "(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V",
                        new MethodInsnNode(Opcodes.INVOKESTATIC, T, "decodeOuter", "(" + O + O + O + O + ")V", false),
                        Opcodes.RETURN, 4);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            // v1.1.5.0: 上行 A→B 包 ID 改写（发包侧）。默认配置关闭时直接放过，
            // 不触碰字节码,保持现有稳定链路原样。
            // v1.1.2.5: registry / tags 处理器是 class_8732 / class_8705，
            // 原来错挂到 config_listener(class_8674) 上，两个分支从未命中。
            if (McMapper.matches(className, "registry_handler") || McMapper.matches(className, "tags_handler")) {
                byte[] out = editConfig(bytes, loader);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            if (McMapper.matches(className, "discarded_payload")) {
                byte[] out = editDiscardedPayload(bytes, loader);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            if (McMapper.matches(className, "disconnect_screen")) {
                byte[] out = editDisconnect(bytes, loader);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            if (McMapper.matches(className, "minecraft")) {
                // v1.0.8.5: Minecraft 主类加载=MC 类库可用，此刻才打开 premain 标记的 GUI
                //（premain 阶段打开会 NoClassDefFoundError: class_2561）
                // v1.3.2.6: agent 侧的 PatchGui 拿不到 Knot 里的 MC 类，这里抛出来会
                // 连带跳过 editMinecraft，onTick 就永远注不进主循环（表现为 Hook 全静默）。
                // GUI 打开失败不能影响注入，单独兜住。
                try {
                    com.twinproxypatch.PatchGui.openIfPending();
                } catch (Throwable t) {
                    System.out.println("[TwinProxyAgent] PatchGui.openIfPending failed: " + t);
                }
                byte[] out = editMinecraft(bytes, loader);
                if (out != null) TRANSFORM_COUNT.incrementAndGet();
                return out;
            }
            return null;
        } catch (Throwable t) {
            LAST_ERROR = className + ": " + t;
            System.out.println("[TwinProxyAgent] transform " + className + " failed: " + t);
            // v1.1.2.5: 首次失败直接打完整堆栈,上一轮只打印一行 toString，
            // 无法判断异常是从 ASM 帧计算还是从 Knot 类加载抛出的。
            if (!STACK_DUMPED) {
                STACK_DUMPED = true;
                t.printStackTrace(System.out);
            }
            return null;
        }
    }

    /** MC / Blaze3d 类型：Agent 的 classloader 解析不了，帧校验一律退化为 Object。 */
    private static boolean isGameType(String n) {
        return n.startsWith("net/minecraft/") || n.startsWith("com/mojang/");
    }

    private static byte[] run(ClassNode cn, byte[] bytes, ClassLoader loader) {
        SafeWriter cw = new SafeWriter(loader);
        cn.accept(cw);
        return cw.toByteArray();
    }

    /* 原来这里是匿名 ClassWriter。 */
    static final class SafeWriter extends ClassWriter {

        private final ClassLoader loader;

        SafeWriter(ClassLoader loader) {
            // v1.1.2.7 关键：不能用 COMPUTE_FRAMES。
            // 重算帧就要 getCommonSuperClass 给出 MC 类的真实公共父类，而 Agent 的
            // classloader 解析不了 MC 类型，只能退化返回 Object , 帧里 locals[1] 被写成
            // java/lang/Object 后，后面的 putfield class_437 就会被验证器判为
            // "Bad type on operand stack"（class_310.method_1507 @172，实测已验证）。
            // 本工程的所有注入都是"净零栈效果"（ALOAD 0 + INVOKESTATIC(...)V 或整段替换
            // 成无分支的直线代码），原 StackMapTable 依然有效，所以只重算 max_stack/max_locals。
            super(ClassWriter.COMPUTE_MAXS);
            this.loader = loader;
        }

        @Override
        protected String getCommonSuperClass(String a, String b) {
            if (a.equals(b)) {
                return a;
            }
            // MC / Blaze3d 类型不在本 Agent 的 classloader 视野内（而且是 Knot 正在
            // defineClass 的那个类），递归解析会被包装成 TypeNotPresentException。
            // 帧校验只需要一个合法上界，Object 恒成立，直接短路。
            if (isGameType(a) || isGameType(b)) {
                return "java/lang/Object";
            }
            try {
                Class<?> ca = load(a);
                Class<?> cb = load(b);
                if (ca == null || cb == null) {
                    return "java/lang/Object";
                }
                if (ca.isAssignableFrom(cb)) {
                    return a;
                }
                if (cb.isAssignableFrom(ca)) {
                    return b;
                }
                if (ca.isInterface() || cb.isInterface()) {
                    return "java/lang/Object";
                }
                do {
                    ca = ca.getSuperclass();
                } while (ca != null && !ca.isAssignableFrom(cb));
                return ca == null ? "java/lang/Object" : ca.getName().replace('.', '/');
            } catch (Throwable t) {
                return "java/lang/Object";
            }
        }

        private Class<?> load(String n) {
            try {
                if (loader != null) {
                    return Class.forName(n.replace('/', '.'), false, loader);
                }
                return Class.forName(n.replace('/', '.'));
            } catch (Throwable t) {
                return null;
            }
        }
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode cn = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    private static boolean hasCall(MethodNode mn, String target) {
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode m = (MethodInsnNode) n;
                if (m.owner.equals(T) && m.name.equals(target)) {
                    return true;
                }
            }
        }
        return false;
    }

    // v1.5.0: 方法体已含任何 com/twinproxypatch 调用 → 判定该目标已被处理过
    // （可能是 Fabric Mod 的 mixin @Overwrite/@Inject 先应用，或本 Agent 重复注入）。
    // 直接跳过，避免"Mod 版 + Agent 版"双重变换互相覆盖/叠加。
    private static boolean alreadyPatched(MethodNode mn) {
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode m = (MethodInsnNode) n;
                if (m.owner.startsWith("com/twinproxypatch/")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean patched(MethodNode mn, String target) {
        return hasCall(mn, target) || alreadyPatched(mn);
    }

    private static byte[] editConnection(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        for (MethodNode mn : cn.methods) {
            if (mn.name.equals(McMapper.get("method_on_pipeline")) && mn.desc.equals("(Lio/netty/channel/ChannelPipeline;)V")) {
                if (patched(mn, "onPipeline")) {
                    continue;
                }
                insertBeforeLastReturn(mn, new InsnList() {
                    {
                        add(new VarInsnNode(Opcodes.ALOAD, 0));
                        add(new VarInsnNode(Opcodes.ALOAD, 1));
                        add(new MethodInsnNode(Opcodes.INVOKESTATIC, T, "onPipeline", "(" + O + O + ")V", false));
                    }
                });
            }
        }
        return run(cn, bytes, loader);
    }

    private static byte[] replaceBody(byte[] bytes, ClassLoader loader, String name, String desc, MethodInsnNode call, int retOp, int args) {
        ClassNode cn = read(bytes);
        for (MethodNode mn : cn.methods) {
            // v1.1.2.8: 抽象/native 方法没有方法体，替换指令会写出 Code 属性，
            // JVM 直接判 ClassFormatError（实测 class_8705 接口崩在这里）。
            if ((mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                continue;
            }
            if (mn.name.equals(name) && mn.desc.equals(desc)) {
                if (patched(mn, call.name)) {
                    continue;
                }
                InsnList list = new InsnList();
                for (int i = 0; i < args; i++) {
                    list.add(new VarInsnNode(Opcodes.ALOAD, i));
                }
                list.add(call);
                list.add(new InsnNode(retOp));
                mn.instructions = list;
                // v1.1.2.5: MethodNode.localVariables 默认为 null（ASM 只在读到
                // LocalVariableNode 时才初始化），原来直接 .clear() 会 NPE，
                // 导致 class_8705 / class_8732 的 hook 全部失败。
                if (mn.tryCatchBlocks != null) mn.tryCatchBlocks.clear();
                if (mn.localVariables != null) mn.localVariables.clear();
                if (mn.visibleLocalVariableAnnotations != null) mn.visibleLocalVariableAnnotations.clear();
                if (mn.invisibleLocalVariableAnnotations != null) mn.invisibleLocalVariableAnnotations.clear();
                if (mn.visibleTypeAnnotations != null) mn.visibleTypeAnnotations.clear();
                if (mn.invisibleTypeAnnotations != null) mn.invisibleTypeAnnotations.clear();
            }
        }
        return run(cn, bytes, loader);
    }

    /**
     * EC ModUI 上行：把「未知通道 payload」的静态 write 改成从 ModUiUplink 队列取字节写出去。
     * 原方法体本来就是空的，所以整段替换。刻意写成分支都没有的直线：
     * 取不到字节就写空数组（等于 0 字节），这样净零栈、原 StackMapTable 继续有效，
     * 不用 COMPUTE_FRAMES（这条路在 v1.1.2.7 已经踩过坑）。
     */
    private static byte[] editDiscardedPayload(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        String owner = cn.name;
        String wantName = McMapper.get("method_payload_write");
        MethodNode target = null;
        for (MethodNode mn : cn.methods) {
            if ((mn.access & Opcodes.ACC_STATIC) == 0) continue;
            if ((mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
            if (target == null && mn.name.equals(wantName)) {
                target = mn;
                continue;
            }
            if (target == null && isPayloadWriteShell(mn, owner)) target = mn;
        }
        if (target == null) return null;
        if (patched(target, "pollOrEmpty")) return null;

        String bufType = "net/minecraft/class_2540";
        InsnList list = new InsnList();
        // byte[] d = ModUiUplink.pollOrEmpty(payload.id().toString());
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        list.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, owner,
                McMapper.get("method_payload_id"), "()Lnet/minecraft/class_2960;", false));
        list.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/class_2960",
                "toString", "()Ljava/lang/String;", false));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                "com/twinproxypatch/agent/ModUiUplink", "pollOrEmpty", "(Ljava/lang/String;)[B", false));
        list.add(new VarInsnNode(Opcodes.ASTORE, 2));
        // buf.writeBytes(d);
        list.add(new VarInsnNode(Opcodes.ALOAD, 1));
        list.add(new VarInsnNode(Opcodes.ALOAD, 2));
        list.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, bufType,
                McMapper.get("method_write_bytes"), "([B)Lnet/minecraft/class_2540;", false));
        list.add(new InsnNode(Opcodes.POP));
        list.add(new InsnNode(Opcodes.RETURN));

        target.instructions = list;
        if (target.tryCatchBlocks != null) target.tryCatchBlocks.clear();
        if (target.localVariables != null) target.localVariables.clear();
        if (target.visibleLocalVariableAnnotations != null) target.visibleLocalVariableAnnotations.clear();
        if (target.invisibleLocalVariableAnnotations != null) target.invisibleLocalVariableAnnotations.clear();
        if (target.visibleTypeAnnotations != null) target.visibleTypeAnnotations.clear();
        if (target.invisibleTypeAnnotations != null) target.invisibleTypeAnnotations.clear();
        return run(cn, bytes, loader);
    }

    /** 兜底识别：static、方法体只剩一条 RETURN、且第一个参数就是 payload 自己 */
    private static boolean isPayloadWriteShell(MethodNode mn, String owner) {
        if (mn.desc == null) return false;
        if (!mn.desc.startsWith("(L" + owner + ";")) return false;
        if (!mn.desc.endsWith(")V")) return false;
        InsnList il = mn.instructions;
        if (il == null || il.size() == 0) return true;
        for (AbstractInsnNode n = il.getFirst(); n != null; n = n.getNext()) {
            int op = n.getOpcode();
            if (op >= 0 && op != Opcodes.RETURN) return false;
        }
        return true;
    }

    /* 上行 A→B 包 ID 改写（落点：codec 的 encode = method_56426）。 */
    private static byte[] injectCodecEncodeIdMap(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        String mName = McMapper.get("method_codec_encode");
        boolean hit = false;
        for (MethodNode mn : cn.methods) {
            if (!mn.name.equals(mName)) {
                continue;
            }
            if (mn.instructions == null || mn.instructions.size() == 0) {
                continue;
            }
            for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n.getOpcode() != Opcodes.INVOKESTATIC) {
                    continue;
                }
                MethodInsnNode m = (MethodInsnNode) n;
                if (!"(Lio/netty/buffer/ByteBuf;I)Lio/netty/buffer/ByteBuf;".equals(m.desc)) {
                    continue;
                }
                // v1.1.8.9: 原来从调用点一路向前找"第一个 ILOAD"，可能跨几十条指令扫到
                // 无关的循环变量/参数槽，把 mapOutbound 插到错的局部变量上，静默改坏发包逻辑。
                // 现在只允许紧邻（最多 3 条有效指令）的 ILOAD；找不到就整类不注入。
                // 常量/字段形式的 ID 不在支持范围,那种情况插进去也需要额外临时槽，风险更高。
                int slot = -1;
                AbstractInsnNode anchor = null;
                int window = 0;
                for (AbstractInsnNode q = n.getPrevious(); q != null; q = q.getPrevious()) {
                    int op = q.getOpcode();
                    if (q instanceof org.objectweb.asm.tree.LabelNode
                            || q instanceof org.objectweb.asm.tree.LineNumberNode
                            || q instanceof org.objectweb.asm.tree.FrameNode) {
                        continue;
                    }
                    if (++window > 3) {
                        break;
                    }
                    if (op == Opcodes.ILOAD) {
                        slot = ((VarInsnNode) q).var;
                        anchor = q;
                        break;
                    }
                    // 只要遇到"写局部变量/改变控制流"的指令，就不再往前找
                    if (op == Opcodes.ISTORE || op == Opcodes.ASTORE || op == Opcodes.GOTO
                            || (op >= Opcodes.IRETURN && op <= Opcodes.RETURN)) {
                        break;
                    }
                }
                if (slot < 0) {
                    LAST_ERROR = "codec encode: id slot not within 3 insns -> A->B skipped";
                    System.out.println("[TwinProxyAgent] " + LAST_ERROR);
                    return bytes;
                }
                InsnList list = new InsnList();
                list.add(new VarInsnNode(Opcodes.ILOAD, slot));
                list.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "com/twinproxypatch/handler/IdRewriteHandler", "mapOutbound", "(I)I", false));
                list.add(new VarInsnNode(Opcodes.ISTORE, slot));
                mn.instructions.insertBefore(anchor, list);
                hit = true;
                break;
            }
            if (hit) {
                break;
            }
        }
        if (!hit) {
            LAST_ERROR = "codec encode: writeVarInt(ByteBuf,int) not found -> A->B skipped";
            System.out.println("[TwinProxyAgent] " + LAST_ERROR);
            return bytes;
        }
        return run(cn, bytes, loader);
    }

    private static byte[] editConfig(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        // v1.1.2.5: 描述符改为从 McMapper 取（原为硬编码），含 MC 类型的 desc 才是跨版本会漂移的部分。
        String descRegistry = McMapper.get("desc_registry_data");
        String descTags = McMapper.get("desc_update_tags");
        for (MethodNode mn : cn.methods) {
            if (mn.name.equals(McMapper.get("method_on_registry_data")) && mn.desc.equals(descRegistry)) {
                replaceWithCall(mn, "handleRegistryData");
            } else if (mn.name.equals(McMapper.get("method_on_update_tags")) && mn.desc.equals(descTags)) {
                replaceWithCall(mn, "handleUpdateTags");
            }
        }
        return run(cn, bytes, loader);
    }

    private static void replaceWithCall(MethodNode mn, String target) {
        // v1.1.2.8: 抽象/native 方法（典型是接口里的方法声明）没有方法体，
        // 替换成调用会生成 Code 属性，JVM 判 ClassFormatError：
        //   "Code attribute in native or abstract methods in class file net/minecraft/class_8705"
        // class_8705 是接口，method_11126 是它的抽象声明,该 hook 之前一直不生效。
        if ((mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            System.out.println("[TwinProxyAgent] skip abstract/native: " + mn.name + mn.desc);
            return;
        }
        InsnList list = new InsnList();
        list.add(new VarInsnNode(Opcodes.ALOAD, 0));
        list.add(new VarInsnNode(Opcodes.ALOAD, 1));
        list.add(new MethodInsnNode(Opcodes.INVOKESTATIC, T, target, "(" + O + O + ")V", false));
        list.add(new InsnNode(Opcodes.RETURN));
        mn.instructions = list;
        // v1.1.2.5: 同 replaceBody，localVariables 可能为 null，直接 clear 会 NPE。
        if (mn.tryCatchBlocks != null) mn.tryCatchBlocks.clear();
        if (mn.localVariables != null) mn.localVariables.clear();
        if (mn.visibleLocalVariableAnnotations != null) mn.visibleLocalVariableAnnotations.clear();
        if (mn.invisibleLocalVariableAnnotations != null) mn.invisibleLocalVariableAnnotations.clear();
        if (mn.visibleTypeAnnotations != null) mn.visibleTypeAnnotations.clear();
        if (mn.invisibleTypeAnnotations != null) mn.invisibleTypeAnnotations.clear();
    }

    private static byte[] editDisconnect(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        for (MethodNode mn : cn.methods) {
            if (!mn.name.equals("<init>")) {
                continue;
            }
            boolean target = mn.desc.equals("(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;)V")
                    || mn.desc.equals("(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;)V")
                    || mn.desc.equals("(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_9812;)V")
                    || mn.desc.equals("(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_9812;Lnet/minecraft/class_2561;)V");
            if (target) {
                if (patched(mn, "onDisconnectedInit")) {
                    continue;
                }
                insertBeforeLastReturn(mn, new InsnList() {
                    {
                        add(new VarInsnNode(Opcodes.ALOAD, 0));
                        add(new MethodInsnNode(Opcodes.INVOKESTATIC, T, "onDisconnectedInit", "(" + O + ")V", false));
                    }
                });
            }
        }
        return run(cn, bytes, loader);
    }

    private static byte[] editMinecraft(byte[] bytes, ClassLoader loader) {
        ClassNode cn = read(bytes);
        for (MethodNode mn : cn.methods) {
            if (mn.name.equals(McMapper.get("method_tick")) && mn.desc.equals("()V")) {
                if (patched(mn, "onTick")) {
                    continue;
                }
                mn.instructions.insert(new InsnList() {
                    {
                        add(new VarInsnNode(Opcodes.ALOAD, 0));
                        add(new MethodInsnNode(Opcodes.INVOKESTATIC, T, "onTick", "(" + O + ")V", false));
                    }
                });
            }
        }
        return run(cn, bytes, loader);
    }

    private static void insertBeforeLastReturn(MethodNode mn, InsnList inject) {
        AbstractInsnNode last = null;
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() == Opcodes.RETURN || n.getOpcode() == Opcodes.ARETURN) {
                last = n;
            }
        }
        if (last != null) {
            mn.instructions.insertBefore(last, inject);
        } else {
            LAST_ERROR = mn.name + ": no RETURN found, injection skipped";
            System.out.println("[TwinProxyAgent] " + LAST_ERROR);
        }
    }
}
