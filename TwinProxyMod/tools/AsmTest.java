// ASM 最小测试：确认 visitMethod / visitLdcInsn 是否被调用
import org.objectweb.asm.*;
import java.nio.file.*;

public class AsmTest {
    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Paths.get(args[0]));
        ClassReader cr = new ClassReader(data);
        cr.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                System.out.println("  method: " + name);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLdcInsn(Object cst) {
                        System.out.println("    ldc: " + cst);
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES);
        System.out.println("done");
    }
}
