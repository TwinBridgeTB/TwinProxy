import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class InjectAgent {
    public static void main(String[] args) throws Exception {
        String jar = args.length > 0 ? args[0] : "TwinProxyPatch-agent.jar";
        File f = new File(jar);
        if (!f.isFile()) {
            System.out.println("[Inject] 找不到 agent jar: " + jar);
            System.exit(1);
        }
        if (args.length > 1 && args[1].matches("\\d+")) {
            System.out.println("[Inject] 直接 attach pid=" + args[1]);
            VirtualMachine vm = VirtualMachine.attach(args[1]);
            try {
                vm.loadAgent(f.getAbsolutePath());
                System.out.println("[Inject] 注入成功: " + f.getAbsolutePath());
            } finally {
                vm.detach();
            }
            return;
        }
        List<VirtualMachineDescriptor> all = VirtualMachine.list();
        List<VirtualMachineDescriptor> hits = new ArrayList<>();
        for (VirtualMachineDescriptor d : all) {
            String dn = d.displayName();
            if (dn.contains("InjectAgent")) {
                continue;
            }
            if (dn.contains("KnotClient") || dn.contains("1.21.11-Fabric")
                    || dn.contains("fabricmc") || dn.contains("ViaFabricPlus")) {
                hits.add(d);
            }
        }
        if (hits.isEmpty()) {
            System.out.println("[Inject] 未找到 B 端游戏进程（请先启动 B 端 Fabric 1.21.11）");
            for (VirtualMachineDescriptor d : all) {
                System.out.println("  运行中: " + d.id() + " " + d.displayName());
            }
            System.exit(1);
        }
        VirtualMachineDescriptor pick = hits.get(0);
        System.out.println("[Inject] 目标进程: " + pick.id() + " " + pick.displayName());
        VirtualMachine vm = VirtualMachine.attach(pick.id());
        try {
            vm.loadAgent(f.getAbsolutePath());
            System.out.println("[Inject] 注入成功: " + f.getAbsolutePath());
        } finally {
            vm.detach();
        }
    }
}
