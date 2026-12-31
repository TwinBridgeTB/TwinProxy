// StringEncryptor - 字节码字符串加密工具
// 用法: java -cp asm-9.7.jar;. StringEncryptor <classes目录> <StringDecrypt输出.java>
// 把 classes 目录下所有 class 的 LDC 字符串常量替换为 StringDecrypt.decrypt(idx) 调用，
// 并生成含加密字符串表的 StringDecrypt.java（需随后 javac 编译进同一目录）。
// 注意：注解值（@Shadow/@Inject 的 method 等）不在 LDC 指令中，不会被加密，Mixin 安全。
import org.objectweb.asm.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public class StringEncryptor {

    // v1.3.2.5: 解密类名参数化。
    //   Patch/Agent/Renderer 三个 jar 原先生成同一个 com.twinproxypatch.StringDecrypt，
    //   但各自的字符串表内容不同；运行时谁先被加载谁生效，另两方按自己的 index 去查
    //   别人的表，off 累加错位后读到 D 末段越界，表现为
    //   StringIndexOutOfBoundsException: Index 189 out of bounds for length 189。
    //   现在由调用方传全限定名，各 jar 各用各的表。
    static String FQN = "com.twinproxypatch.StringDecrypt";
    static String SKIP = "com/twinproxypatch/StringDecrypt";
    static String PKG = "com.twinproxypatch";
    static String SIMPLE = "StringDecrypt";

    // 收集到的字符串（按出现顺序）
    static final List<String> strings = new ArrayList<>();
    static final Map<String, Integer> seen = new HashMap<>();

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: StringEncryptor <classesDir> <outJavaFile> [fqcn]");
            System.exit(1);
        }
        if (args.length >= 3 && args[2] != null && args[2].trim().length() > 0) {
            FQN = args[2].trim();
            SKIP = FQN.replace('.', '/');
            int dot = FQN.lastIndexOf('.');
            PKG = dot > 0 ? FQN.substring(0, dot) : "";
            SIMPLE = FQN.substring(dot + 1);
        }
        System.out.println("target class = " + FQN);
        Path root = Paths.get(args[0]);
        List<Path> classFiles = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            s.filter(p -> p.toString().endsWith(".class")).forEach(classFiles::add);
        }

        // 第一遍：收集所有字符串
        System.out.println("classFiles=" + classFiles.size());
        for (Path p : classFiles) {
            String internal = internalName(root, p);
            if (internal.equals(SKIP)) continue;
            byte[] data = Files.readAllBytes(p);
            ClassReader cr = new ClassReader(data);
            int before = strings.size();
            cr.accept(new Collector(), ClassReader.SKIP_FRAMES);
            System.out.println("collect " + internal + " +" + (strings.size() - before));
        }

        // 第二遍：替换 LDC
        for (Path p : classFiles) {
            String internal = internalName(root, p);
            if (internal.equals(SKIP)) continue;
            byte[] data = Files.readAllBytes(p);
            ClassReader cr = new ClassReader(data);
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cr.accept(new EncryptVisitor(cw), ClassReader.SKIP_FRAMES);
            Files.write(p, cw.toByteArray());
        }

        // 生成 StringDecrypt.java
        // v1.0.9.4: D/L 改以 String 常量（反斜杠u 四hex 转义）存储——String 走常量池 ConstantValue，
        // 不生成 <clinit> 字节码，彻底规避 javac "code too large"（全量 int[] 数组的
        // <clinit> 超过 64KB 上限，DEFINE_LIST 全量注入后字符串增至 467 个即触发）。
        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(PKG).append(";\n\n");
        sb.append("public final class ").append(SIMPLE).append(" {\n");
        sb.append("    private static final int SEG = 1000;\n");
        // D: 加密后的字符数据，每 1000 个 char 切一个 String 段
        sb.append("    private static final String[] D = {\n");
        StringBuilder dseg = new StringBuilder();
        int dcount = 0;
        for (String s : strings) {
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                // 每个字符 XOR 位置相关密钥
                int v = (int) ch ^ (0x5A5A ^ (i * 131 + 7));
                dseg.append(esc(v));
                if (++dcount % 1000 == 0) {
                    sb.append("        \"").append(dseg).append("\",\n");
                    dseg.setLength(0);
                }
            }
        }
        if (dseg.length() > 0) {
            sb.append("        \"").append(dseg).append("\",\n");
        }
        sb.append("    };\n");
        // L: 各字符串长度（467 个 char，一段 String 足够）
        sb.append("    private static final String L = \"");
        for (String s : strings) {
            sb.append(esc(s.length()));
        }
        sb.append("\";\n\n");
        sb.append("    public static String decrypt(int index) {\n");
        sb.append("        int off = 0;\n");
        sb.append("        for (int i = 0; i < index; i++) off += L.charAt(i);\n");
        sb.append("        int n = L.charAt(index);\n");
        sb.append("        char[] c = new char[n];\n");
        sb.append("        int seg = off / SEG, pos = off % SEG;\n");
        sb.append("        String d = D[seg];\n");
        sb.append("        for (int i = 0; i < n; i++) {\n");
        sb.append("            if (pos >= SEG) { d = D[++seg]; pos = 0; }\n");
        sb.append("            c[i] = (char)(d.charAt(pos++) ^ (0x5A5A ^ (i * 131 + 7)));\n");
        sb.append("        }\n");
        sb.append("        return new String(c);\n");
        sb.append("    }\n");
        sb.append("}\n");
        Files.write(Paths.get(args[1]), sb.toString().getBytes("UTF-8"));

        System.out.println("encrypted " + strings.size() + " strings");
    }

    static String internalName(Path root, Path p) {
        return root.relativize(p).toString().replace('\\', '/').replaceAll("\\.class$", "");
    }

    // 字符转义：危险值（控制符/引号/反斜杠）用 octal 转义，避免反斜杠u000a 等被 javac
    // 早期翻译成真实换行/引号破坏字符串字面量；其余用反斜杠u 转义
    // 注意：v 必须先 & 0xFFFF——密钥 (i*131+7) 在 i>=500 时超过 16 位，异或结果可能 >0xFFFF，
    // 若不截断会生成 \u1cfd2 这类超 4 位转义，javac 只取前 4 位造成错位
    static String esc(int v) {
        v &= 0xFFFF;
        if (v < 0x20 || v == 0x22 || v == 0x5C) {
            return String.format("\\%03o", v);
        }
        return String.format("\\u%04x", v);
    }

    static class Collector extends ClassVisitor {
        Collector() { super(Opcodes.ASM9); }
        @Override
        public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitLdcInsn(Object cst) {
                    if (cst instanceof String) {
                        String s = (String) cst;
                        if (!seen.containsKey(s)) {
                            seen.put(s, strings.size());
                            strings.add(s);
                        }
                    }
                }
            };
        }
    }

    static class EncryptVisitor extends ClassVisitor {
        EncryptVisitor(ClassVisitor cv) { super(Opcodes.ASM9, cv); }
        @Override
        public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
            MethodVisitor mv = super.visitMethod(a, n, d, s, e);
            return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public void visitLdcInsn(Object cst) {
                    if (cst instanceof String) {
                        String s = (String) cst;
                        int idx = seen.get(s);
                        // LDC int idx
                        super.visitLdcInsn(idx);
                        // invokestatic StringDecrypt.decrypt(int):String
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,
                            SKIP, "decrypt",
                            "(I)Ljava/lang/String;", false);
                    } else {
                        super.visitLdcInsn(cst);
                    }
                }
            };
        }
    }
}
