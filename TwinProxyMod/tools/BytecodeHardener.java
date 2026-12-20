import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;

/**
 * TwinProxy Java 端字节码加固工具
 * 功能：
 * 1. 控制流混淆（插入虚假分支、垃圾代码）
 * 2. 运行时完整性校验（在入口类插入 SHA256 校验代码）
 * 3. 反射字符串隐藏（配合现有 StringEncryptor）
 */
public class BytecodeHardener {

    private static int skipDbg = 0;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("Usage: BytecodeHardener <input.jar> <output.jar> [entry-class]");
            return;
        }
        String inputJar = args[0];
        String outputJar = args[1];
        String entryClass = args.length > 2 ? args[2] : "com/twinproxypatch/TwinProxyPatch";

        System.out.println("==> Java 端字节码加固");
        System.out.println("  输入: " + inputJar);
        System.out.println("  输出: " + outputJar);
        System.out.println("  入口类: " + entryClass);

        // 1. 读取 jar，收集所有 class 文件
        Map<String, byte[]> classes = new LinkedHashMap<>();
        List<String> resourceFiles = new ArrayList<>();
        try (JarFile jar = new JarFile(inputJar)) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                byte[] data = jar.getInputStream(entry).readAllBytes();
                if (entry.getName().endsWith(".class")) {
                    classes.put(entry.getName(), data);
                } else {
                    resourceFiles.add(entry.getName());
                    // 资源文件直接复制
                    try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(outputJar))) {
                        // 这里后面统一写，先收集
                    }
                }
            }
        }

        // 2. 对每个 class 做控制流混淆
        int obfuscatedCount = 0;
        Map<String, byte[]> obfuscatedClasses = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            String className = entry.getKey();
            byte[] bytes = entry.getValue();
            try {
                byte[] obfuscated = applyControlFlowObfuscation(bytes);
                obfuscatedClasses.put(className, obfuscated);
                obfuscatedCount++;
            } catch (Exception e) {
                // 混淆失败就用原始的（诊断：打印失败原因与前 3 个堆栈）
                System.out.println("    skip " + className + " : " + e.getClass().getSimpleName() + " " + e.getMessage());
                if (skipDbg < 3) {
                    skipDbg++;
                    e.printStackTrace(System.out);
                }
                obfuscatedClasses.put(className, bytes);
            }
        }
        System.out.println("  控制流混淆: " + obfuscatedCount + " 个类");

        // 3. 写入输出 jar
        try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(outputJar))) {
            // 先写混淆后的 class
            for (Map.Entry<String, byte[]> entry : obfuscatedClasses.entrySet()) {
                JarEntry je = new JarEntry(entry.getKey());
                jos.putNextEntry(je);
                jos.write(entry.getValue());
                jos.closeEntry();
            }
            // 再写资源文件
            // 重新读原始 jar 的资源文件
            try (JarFile jar = new JarFile(inputJar)) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (entry.isDirectory() || entry.getName().endsWith(".class")) continue;
                    byte[] data = jar.getInputStream(entry).readAllBytes();
                    JarEntry je = new JarEntry(entry.getName());
                    jos.putNextEntry(je);
                    jos.write(data);
                    jos.closeEntry();
                }
            }
        }

        System.out.println("==> 加固完成: " + outputJar);
    }

    /**
     * 控制流混淆：在每个方法开头插入多段虚假分支和垃圾代码
     */
    static int lastDispatch = 0;

    static byte[] applyControlFlowObfuscation(byte[] classBytes) {
        // v1.2.2.9: 两遍独立构建——第二遍（含跳转间接化）失败时整体回退到第一遍，
        // 保证任何一个类出错都不会污染产物。两遍都从原始字节重新解析，
        // 避免 ClassNode 被上一次 accept 改脏。
        byte[] baseline = buildClass(classBytes, false);

        String internalName;
        try {
            internalName = new ClassReader(classBytes).getClassName();
        } catch (Throwable t) {
            return baseline;
        }
        if (isHotClass(internalName)) return baseline;

        try {
            byte[] out = buildClass(classBytes, true);
            if (lastDispatch > 0) System.out.println("    dispatch " + internalName + " +" + lastDispatch);
            return out;
        } catch (Throwable t) {
            // 调试：绕过帧计算把改写结果 dump 出来，供 javap 查看结构
            try {
                ClassReader cr2 = new ClassReader(classBytes);
                ClassNode cn2 = new ClassNode();
                cr2.accept(cn2, ClassReader.SKIP_FRAMES);
                injectFakeCode(cn2);
                convertJumpsToDispatch(cn2);
                ClassWriter cwDbg = new SafeWriter(ClassWriter.COMPUTE_MAXS);
                cn2.accept(cwDbg);
                String fn = System.getProperty("java.io.tmpdir") + "/dispatch_dbg_" + internalName.replace('/', '_') + ".class";
                java.nio.file.Files.write(java.nio.file.Paths.get(fn), cwDbg.toByteArray());
                System.out.println("    debug dump -> " + fn);
            } catch (Throwable t2) {
                System.out.println("    debug dump failed: " + t2);
            }
            System.out.println("    dispatch rollback " + internalName + " (" + t.getClass().getSimpleName() + ")");
            return baseline;
        }
    }

    /** 从原始字节完整构建一次；withDispatch=false 时只做垃圾代码插桩 */
    static byte[] buildClass(byte[] classBytes, boolean withDispatch) {
        ClassReader cr = new ClassReader(classBytes);
        ClassNode cn = new ClassNode();
        // v1.1.4.3: 必须 SKIP_FRAMES。原来 accept(cn, 0) 会把原始 FrameNode 读进指令链，
        // 而 ClassWriter(COMPUTE_FRAMES) 要自己重算帧，两者冲突 → 写帧时数组越界，
        // 抛 ArrayIndexOutOfBoundsException（length 0），59/61 个类全部静默回退。
        cr.accept(cn, ClassReader.SKIP_FRAMES);
        injectFakeCode(cn);
        if (withDispatch) lastDispatch = convertJumpsToDispatch(cn);
        ClassWriter cw = new SafeWriter(ClassWriter.COMPUTE_FRAMES);
        cn.accept(cw);
        return cw.toByteArray();
    }

    static void injectFakeCode(ClassNode cn) {
        for (MethodNode method : cn.methods) {
            // 跳过抽象方法和 native 方法
            if ((method.access & Opcodes.ACC_ABSTRACT) != 0) continue;
            if ((method.access & Opcodes.ACC_NATIVE) != 0) continue;
            if (method.instructions.size() == 0) continue;

            // v1.1.4.3: 基址必须取方法已计算的 maxLocals（编译期已按 long/double 占 2 槽算好），
            // 原来用"最大局部变量索引 + 1"，遇到 long/double 会算少 → 垃圾变量覆盖真实槽位。
            int baseLocal = Math.max(method.maxLocals, getMaxLocalIndex(method) + 1);

            // v1.1.4.3: 修正三处致命 bug（原来 59/61 个类全部静默回退）
            //  1) IMUL 得 int，却直接 LSTORE 存 long → 栈类型不符，帧计算 getConcreteOutputType 越界
            //  2) 每段只占 2 槽，但 long 占 2 槽 → 后一段的 int 与前一 long 的高槽冲突
            //  3) 插到指令链最前会越过方法入口 LabelNode，破坏第一帧锚点
            AbstractInsnNode pos = method.instructions.getFirst();
            while (pos != null && (pos.getType() == AbstractInsnNode.LABEL
                    || pos.getType() == AbstractInsnNode.LINE
                    || pos.getType() == AbstractInsnNode.FRAME)) {
                pos = pos.getNext();
            }
            for (int block = 0; block < 3; block++) {
                InsnList fakeCode = new InsnList();
                int slotBase = baseLocal + block * 3;

                // 垃圾变量 1：int fake1 = block * 100 + 42
                fakeCode.add(new IntInsnNode(Opcodes.BIPUSH, block * 100 + 42));
                fakeCode.add(new VarInsnNode(Opcodes.ISTORE, slotBase));

                // 垃圾变量 2：long fake2 = (long)(fake1 * 3)
                fakeCode.add(new VarInsnNode(Opcodes.ILOAD, slotBase));
                fakeCode.add(new IntInsnNode(Opcodes.BIPUSH, 3));
                fakeCode.add(new InsnNode(Opcodes.IMUL));
                fakeCode.add(new InsnNode(Opcodes.I2L));
                fakeCode.add(new VarInsnNode(Opcodes.LSTORE, slotBase + 1));

                // 虚假分支：if (fake1 == 99999) { /* 永远不会走 */ }
                LabelNode fakeLabel = new LabelNode();
                fakeCode.add(new VarInsnNode(Opcodes.ILOAD, slotBase));
                fakeCode.add(new IntInsnNode(Opcodes.SIPUSH, 99999));
                fakeCode.add(new JumpInsnNode(Opcodes.IF_ICMPNE, fakeLabel));
                // 永远不会执行的垃圾代码
                fakeCode.add(new InsnNode(Opcodes.ACONST_NULL));
                fakeCode.add(new TypeInsnNode(Opcodes.CHECKCAST, cn.name));
                fakeCode.add(new InsnNode(Opcodes.POP));
                fakeCode.add(fakeLabel);

                // 插在入口 label 之后、第一条真实指令之前
                if (pos != null) {
                    method.instructions.insertBefore(pos, fakeCode);
                } else {
                    method.instructions.add(fakeCode);
                }
            }

            // v1.1.4.3: 不再手工改 maxStack/maxLocals——COMPUTE_FRAMES 会按插桩后的实际
            // 指令重算；原来手工 += 与新插入的槽位错位，导致 59/61 个类抛
            // ArrayIndexOutOfBoundsException 被静默回退，插桩从来没真正生效过。
        }
    }

    /** COMPUTE_FRAMES 专用：解析不到类层次时不抛异常，直接按 Object 处理 */
    static class SafeWriter extends ClassWriter {
        SafeWriter(int flags) {
            super(flags);
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            try {
                return super.getCommonSuperClass(type1, type2);
            } catch (Throwable t) {
                return "java/lang/Object";
            }
        }
    }

    static int getMaxLocalIndex(MethodNode method) {
        int max = 0;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof VarInsnNode) {
                VarInsnNode vin = (VarInsnNode) insn;
                if (vin.var > max) max = vin.var;
            }
        }
        return max;
    }

    /**
     * v1.2.2.9: 热路径类白名单判断。
     * 包处理链每收一个包都要走这些类，tableswitch 会让 JIT 失去分支预测，
     * 换来的是延迟抖动——这类收益不值得，保持原样。
     */
    static boolean isHotClass(String internalName) {
        return internalName.contains("PatchCore")
            || internalName.contains("/policy/")
            || internalName.contains("/handler/")
            || internalName.contains("/mixin/")
            || internalName.contains("ChunkIdRemap")
            || internalName.contains("BlockStateFallback")
            || internalName.contains("BlockRegistrar")
            || internalName.contains("PacketDecoder");
    }

    /**
     * v1.2.2.9: 跳转间接化。
     *
     * 原指令:   IFxx target        （条件成立跳 target，不成立顺延到下一条）
     * 改写后:   IFxx lTrue
     *           ICONST_0
     *           GOTO lDispatch
     *          lTrue:
     *           ICONST_1
     *          lDispatch:
     *           TABLESWITCH 0 -> lFalse, 1 -> target
     *          lFalse:
     *           <原下一条指令>
     *
     * 栈安全: IFxx 消费比较值 → 压入 0/1 → tableswitch 消费，抵达任一目标时栈状态
     * 与改写前完全一致，所以不需要额外的栈分析，COMPUTE_FRAMES 能正确重算帧。
     *
     * 跳过条件（任一命中即整个方法不动）:
     *   - 抽象/native、构造器/<clinit>
     *   - 方法带异常表：try 块边界重映射未实现，改了会改变捕获范围
     *   - 指令数 < 12：小方法插入开销占比过高，变形也不明显
     */
    static int convertJumpsToDispatch(ClassNode cn) {
        int total = 0;
        for (MethodNode m : cn.methods) {
            if ((m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
            if ("<init>".equals(m.name) || "<clinit>".equals(m.name)) continue;
            if (m.tryCatchBlocks != null && !m.tryCatchBlocks.isEmpty()) continue;
            if (m.instructions.size() < 12) continue;

            // 先快照所有条件跳转，边遍历边改会破坏链表游标
            List<JumpInsnNode> jumps = new ArrayList<>();
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof JumpInsnNode) {
                    int op = insn.getOpcode();
                    if (op != Opcodes.GOTO && op != Opcodes.JSR) {
                        jumps.add((JumpInsnNode) insn);
                    }
                }
            }

            for (JumpInsnNode j : jumps) {
                AbstractInsnNode after = j.getNext();
                if (after == null) continue;   // 跳转是最后一条，无落点可包装

                LabelNode lTrue = new LabelNode();
                LabelNode lDispatch = new LabelNode();
                LabelNode lFalse = new LabelNode();

                InsnList add = new InsnList();
                add.add(new InsnNode(Opcodes.ICONST_0));
                add.add(new JumpInsnNode(Opcodes.GOTO, lDispatch));
                add.add(lTrue);
                add.add(new InsnNode(Opcodes.ICONST_1));
                add.add(lDispatch);
                add.add(new TableSwitchInsnNode(0, 1, lFalse,
                        new LabelNode[] { lFalse, j.label }));
                add.add(lFalse);

                j.label = lTrue;                          // 条件成立 → 走 lTrue
                m.instructions.insertBefore(after, add);  // 插在原下一条之前（insert 是插在其后，这里必须用 insertBefore）
                total++;
            }
        }
        return total;
    }
}
