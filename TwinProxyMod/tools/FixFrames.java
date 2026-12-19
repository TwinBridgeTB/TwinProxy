import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

public class FixFrames {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: FixFrames <classfile-or-dir>");
            return;
        }
        Path p = Paths.get(args[0]);
        java.util.List<Path> targets = new java.util.ArrayList<>();
        if (Files.isDirectory(p)) {
            try (java.util.stream.Stream<Path> walk = Files.walk(p)) {
                walk.filter(f -> f.toString().endsWith(".class")).forEach(targets::add);
            }
        } else {
            targets.add(p);
        }
        for (Path f : targets) {
            fix(f);
        }
        System.out.println("frames fixed: " + targets.size() + " class(es)");
    }

    private static void fix(Path p) throws Exception {
        byte[] bytes = Files.readAllBytes(p);
        ClassNode cn = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(cn, 0);
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
            @Override
            protected String getCommonSuperClass(String a, String b) {
                if (a.equals(b)) {
                    return a;
                }
                try {
                    return super.getCommonSuperClass(a, b);
                } catch (Throwable t) {
                    return "java/lang/Object";
                }
            }
        };
        cn.accept(cw);
        Files.write(p, cw.toByteArray());
        System.out.println("frames fixed: " + p);
    }
}
