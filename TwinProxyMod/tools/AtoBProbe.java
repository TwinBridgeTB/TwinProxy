import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * A→B 注入可行性静态探针。
 * 用与 AgentTransformer.injectCodecEncodeIdMap 完全相同的匹配条件，
 * 在真实的 client-intermediary.jar 字节码上验证能否定位到 id 槽位。
 * 只读不改写，不启动游戏。
 */
public final class AtoBProbe {

    public static void main(String[] args) throws Exception {
        String jar = args[0];
        String cls = args.length > 1 ? args[1] : "net/minecraft/class_9136.class";
        String method = args.length > 2 ? args[2] : "method_56426";

        ZipFile zf = new ZipFile(jar);
        try {
            ZipEntry e = zf.getEntry(cls);
            if (e == null) {
                System.out.println("[probe] 找不到 " + cls);
                return;
            }
            ClassNode cn = new ClassNode();
            new ClassReader(zf.getInputStream(e)).accept(cn, ClassReader.SKIP_FRAMES);
            System.out.println("[probe] 类 " + cn.name + " 方法数=" + cn.methods.size());

            boolean found = false;
            for (MethodNode mn : cn.methods) {
                if (!mn.name.equals(method)) {
                    continue;
                }
                found = true;
                System.out.println("[probe] 找到 " + method + mn.desc);
                int hit = 0;
                for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
                    if (n.getOpcode() != Opcodes.INVOKESTATIC) {
                        continue;
                    }
                    MethodInsnNode m = (MethodInsnNode) n;
                    if (!"(Lio/netty/buffer/ByteBuf;I)Lio/netty/buffer/ByteBuf;".equals(m.desc)) {
                        continue;
                    }
                    System.out.println("[probe]   命中 writeVarInt: " + m.owner + "." + m.name + m.desc);
                    for (AbstractInsnNode p = n.getPrevious(); p != null; p = p.getPrevious()) {
                        if (p.getOpcode() == Opcodes.ILOAD) {
                            System.out.println("[probe]   id 槽 = " + ((VarInsnNode) p).var + " -> 可以注入");
                            break;
                        }
                    }
                    hit++;
                }
                System.out.println("[probe]   命中次数 = " + hit);
            }
            if (!found) {
                System.out.println("[probe] 未找到方法 " + method);
            }
        } finally {
            zf.close();
        }
    }
}
