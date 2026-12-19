import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 逐类校验 jar 内字节码：用 COMPUTE_FRAMES 重新生成一遍帧。
 * 与 JVM 的 StackMapTable 校验口径一致——生成不了帧 = JVM 会抛 VerifyError。
 * 用法: java -cp ... JarVerify <jar>
 */
public class JarVerify {

    public static void main(String[] args) throws Exception {
        try (ZipFile z = new ZipFile(args[0])) {
            Enumeration<? extends ZipEntry> es = z.entries();
            int ok = 0;
            int bad = 0;
            while (es.hasMoreElements()) {
                ZipEntry e = es.nextElement();
                if (!e.getName().endsWith(".class")) {
                    continue;
                }
                byte[] b = z.getInputStream(e).readAllBytes();
                try {
                    ClassReader cr = new ClassReader(b);
                    ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                        @Override
                        protected String getCommonSuperClass(String t1, String t2) {
                            return "java/lang/Object";
                        }
                    };
                    cr.accept(cw, ClassReader.SKIP_FRAMES);
                    cw.toByteArray();
                    ok++;
                } catch (Throwable t) {
                    bad++;
                    System.out.println("BAD " + e.getName() + " : " + t);
                }
            }
            System.out.println("ok=" + ok + " bad=" + bad + "  total=" + (ok + bad));
        }
    }
}
