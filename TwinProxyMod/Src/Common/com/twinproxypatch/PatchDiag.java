package com.twinproxypatch;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/* TwinProxy Jar 自重诊断（v1.2.2.0）。 */
public final class PatchDiag {

    private PatchDiag() {
    }

    /** 最近一次生成的结论（PASS/WARN/FAIL），GUI 弹窗用 */
    private static volatile String lastVerdict = "?";

    public static String lastVerdict() {
        return lastVerdict;
    }

    /** 生成并落盘，返回报告路径（失败返回空串）。GUI 按钮直接调这个。 */
    public static String run() {
        String body = text();
        Path out = write(body);
        PatchLog.info("【诊断】Jar 诊断报告：" + (out != null ? out.toString() : "写入失败"));
        return out != null ? out.toString() : "";
    }

    // ================= 报告正文 =================

    public static String text() {
        List<String> fails = new ArrayList<String>();
        List<String> warns = new ArrayList<String>();
        StringBuilder sb = new StringBuilder();

        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        sb.append("TwinProxy Jar 诊断报告\n");
        sb.append("生成时间：").append(stamp).append("\n");
        sb.append("Mod 版本：").append(TwinProxyPatch.runtimeVersion()).append("\n");
        sb.append("Java    ：").append(System.getProperty("java.version"))
                .append("（").append(System.getProperty("java.vm.name", "?")).append("）\n");
        sb.append("系统    ：").append(System.getProperty("os.name", "?"))
                .append(' ').append(System.getProperty("os.arch", "?")).append("\n");
        sb.append("进程    ：pid ").append(currentPid())
                .append("，堆上限 ").append(mb(Runtime.getRuntime().maxMemory())).append(" MB\n");
        sb.append("判定标准：类/方法缺失或 jar 混版判 FAIL，环境与连接问题只记 WARN\n\n");

        // ---- 1. 本 mod jar ----
        Path self = selfJar();
        if (self != null && Files.exists(self)) {
            sb.append("[OK]   Mod jar  ：").append(self).append("（")
                    .append(fileSize(self)).append("，").append(fileTime(self)).append("）\n");
        } else {
            sb.append("[WARN] Mod jar  ：取不到自身路径（混淆/加载器差异，不影响运行）\n");
            warns.add("取不到 mod jar 自身路径，无法核对版本是否一致");
        }

        // ---- 2. agent jar（-javaagent 实际指向） ----
        Path agent = agentArgPath();
        if (agent == null) {
            sb.append("[WARN] Agent    ：启动参数里没有 -javaagent\n");
            warns.add("启动参数里没有 -javaagent（是否为启动器覆盖了 JVM 参数？）");
        } else if (!Files.exists(agent)) {
            sb.append("[FAIL] Agent    ：").append(agent).append(" , 文件不存在\n");
            fails.add("agent jar 不存在：" + agent + "（启动器里的路径已失效）");
        } else {
            sb.append("[OK]   Agent    ：").append(agent).append("（")
                    .append(fileSize(agent)).append("，").append(fileTime(agent)).append("）\n");
        }

        // ---- 3. 两份 jar 里的 LogTexts 是否同一实现（混版判定） ----
        String flavorAgent = agent != null && Files.exists(agent) ? logTextsFlavor(agent) : "MISSING";
        String flavorMod = self != null && Files.exists(self) ? logTextsFlavor(self) : "MISSING";
        sb.append("       类校验   ：mod=").append(describeFlavor(flavorMod))
                .append("，agent=").append(describeFlavor(flavorAgent)).append("\n");
        if ("OLD".equals(flavorAgent) && "toEnglish".equals(flavorMod)) {
            sb.append("[FAIL] 混版     ：agent 是 1.2.1.5 的旧混淆版，mod 是 toEnglish 版 , 已确认是闪退原因\n");
            fails.add("agent jar 是旧混淆版（LogTexts 方法名不匹配），必须换成与 mod 同版本的 agent");
        } else if ("MISSING".equals(flavorAgent) && agent != null) {
            warns.add("agent jar 里找不到 LogTexts.class（可能已被彻底混淆，需人工确认版本）");
        }

        // ---- 4. 运行时真调一次 LogTexts ----
        String runtimeProbe;
        try {
            String en = LogTexts.toEnglish("测试");
            boolean cjk = LogTexts.hasCjk("测试");
            runtimeProbe = "toEnglish/hasCjk 可调用，返回 \"" + en + "\"，hasCjk=" + cjk;
            sb.append("[OK]   运行时   ：").append(runtimeProbe).append("\n");
        } catch (Throwable t) {
            runtimeProbe = t.getClass().getName() + ": " + t.getMessage();
            sb.append("[FAIL] 运行时   ：").append(runtimeProbe).append("\n");
            fails.add("运行时调用 LogTexts 失败（" + t.getClass().getSimpleName()
                    + "），日志/翻译会直接抛异常导致崩溃");
        }

        // ---- 5. 连接状态 ----
        boolean connected = false;
        boolean inWorld = false;
        boolean single = false;
        try {
            connected = PatchCore.isConnected();
            inWorld = PatchCore.isInWorld();
            single = PatchCore.isSinglePlayer();
        } catch (Throwable ignored) {
        }
        String target = "";
        try {
            target = PatchCore.lastTarget();
        } catch (Throwable ignored) {
        }
        String link;
        if (connected) {
            link = "已连接" + (target != null && !target.isEmpty() ? " → " + target : "");
        } else if (inWorld) {
            link = "已进入世界（" + (single ? "单人" : "多人") + "），但未检测到服务器连接";
        } else {
            link = "未进入世界（主菜单 / 多人列表）";
        }
        sb.append("[..]   连接     ：").append(link).append("\n");
        if (!connected) {
            warns.add("当前没有连上服务器，连接链路未验证（进服后再生成一次才有意义）");
        } else if (target != null && !target.isEmpty() && target.indexOf("127.0.0.1") < 0) {
            warns.add("目标地址不是 127.0.0.1（" + target + "），可能没走 TwinProxy 端口");
        }

        // ---- 6. ViaFabricPlus 目标版本 ----
        String via = viaTarget();
        sb.append("[..]   Via 目标 ：").append(via).append("\n");
        if (via.contains("1.21.8") || via.contains("1.21.7")) {
            // 匹配即可
        } else if (!via.startsWith("读取") && !via.startsWith("未知")) {
            warns.add("Via 目标版本是 " + via + "，与 A 端 1.21.8 不一致，可能被判 Incompatible");
        }

        // ---- 7. 日志与最近错误 ----
        sb.append("       日志     ：").append(PatchLog.logFilePath()).append("\n");
        List<String> errs = recentErrors(5);
        if (errs.isEmpty()) {
            sb.append("       最近错误 ：无\n");
        } else {
            sb.append("       最近错误 ：\n");
            for (int i = 0; i < errs.size(); i++) {
                sb.append("         ").append(errs.get(i)).append('\n');
            }
            boolean fatal = false;
            for (int i = 0; i < errs.size(); i++) {
                String e = errs.get(i);
                if (e.contains("NoSuchMethodError") || e.contains("NoClassDefFoundError")) {
                    fatal = true;
                }
            }
            if (fatal) {
                fails.add("日志里有 NoSuchMethodError/NoClassDefFoundError（jar 混版或依赖缺失）");
            } else {
                warns.add("日志里有错误行，见「最近错误」");
            }
        }

        // ---- 8. 结论 ----
        String verdict = fails.isEmpty() ? (warns.isEmpty() ? "PASS" : "WARN") : "FAIL";
        lastVerdict = verdict;
        sb.append('\n');
        if (!fails.isEmpty()) {
            sb.append("阻断项：\n");
            for (int i = 0; i < fails.size(); i++) {
                sb.append("  ! ").append(fails.get(i)).append('\n');
            }
        }
        if (!warns.isEmpty()) {
            sb.append("提示项：\n");
            for (int i = 0; i < warns.size(); i++) {
                sb.append("  - ").append(warns.get(i)).append('\n');
            }
        }
        sb.append("结论：").append(verdict);
        if ("PASS".equals(verdict)) {
            sb.append(" , jar 版本一致、LogTexts 可用、连接正常");
        } else if ("WARN".equals(verdict)) {
            sb.append(" , 能跑，但有需要留意的地方");
        } else {
            sb.append(" , 有阻断项，进服会崩或连不上");
        }
        sb.append('\n');
        return sb.toString();
    }

    // ================= 工具 =================

    private static Path write(String body) {
        try {
            // v1.2.10.0: 诊断报告跟日志走同一个目录（DLL 的 exe 同级 Logs）
            Path dir = java.nio.file.Paths.get(PatchLog.resolveLogDir(""));
            Files.createDirectories(dir);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
            Path out = dir.resolve("Jar诊断报告_" + stamp + ".txt");
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            OutputStream os = Files.newOutputStream(out);
            try {
                // 与 EXE 侧一致：UTF-8 BOM，防按 ANSI 打开乱码
                os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
                os.write(data);
            } finally {
                os.close();
            }
            return out;
        } catch (Throwable t) {
            PatchLog.error("【诊断】报告写入失败：" + t);
            return null;
        }
    }

    private static long currentPid() {
        try {
            return ProcessHandle.current().pid();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String mb(long bytes) {
        return String.valueOf(bytes / (1024 * 1024));
    }

    private static String fileSize(Path p) {
        try {
            long n = Files.size(p);
            if (n >= 1024 * 1024) return String.format("%.2f MB", n / 1048576.0);
            return n + " B";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String fileTime(Path p) {
        try {
            long t = Files.getLastModifiedTime(p).toMillis();
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(t));
        } catch (Throwable t) {
            return "?";
        }
    }

    private static Path selfJar() {
        try {
            java.security.CodeSource cs = PatchDiag.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                Path p = Paths.get(cs.getLocation().toURI());
                if (Files.isRegularFile(p)) return p;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Path agentArgPath() {
        try {
            List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a != null && a.startsWith("-javaagent:")) {
                    String rest = a.substring("-javaagent:".length());
                    int eq = rest.indexOf('=');
                    if (eq > 0) rest = rest.substring(0, eq);
                    if (!rest.isEmpty()) return Paths.get(rest);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* 读 jar 里的 LogTexts.class，看常量池里是 "toEnglish" 还是旧的 "b"。 */
    private static String logTextsFlavor(Path jar) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(jar.toFile());
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String name = ze.getName();
                if (!name.endsWith("LogTexts.class")) {
                    continue;
                }
                byte[] buf = readAll(zf.getInputStream(ze));
                String s = new String(buf, StandardCharsets.ISO_8859_1);
                if (s.contains("toEnglish") && s.contains("hasCjk")) {
                    return "toEnglish";
                }
                return "OLD";
            }
            return "MISSING";
        } catch (Throwable t) {
            return "MISSING";
        } finally {
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String describeFlavor(String f) {
        if ("toEnglish".equals(f)) return "toEnglish 版";
        if ("OLD".equals(f)) return "旧混淆版(1.2.1.5)";
        if ("MISSING".equals(f)) return "找不到 LogTexts.class";
        return f;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        byte[] tmp = new byte[8192];
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try {
            int n;
            while ((n = in.read(tmp)) > 0) {
                bos.write(tmp, 0, n);
            }
        } finally {
            in.close();
        }
        return bos.toByteArray();
    }

    private static String viaTarget() {
        try {
            Path cfg = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getConfigDir().resolve("viafabricplus").resolve("settings.json");
            if (!Files.exists(cfg)) {
                return "未找到 settings.json";
            }
            String s = new String(Files.readAllBytes(cfg), StandardCharsets.UTF_8);
            int i = s.indexOf("\"selected-protocol-version\"");
            if (i < 0) {
                return "配置里没有 selected-protocol-version";
            }
            int c = s.indexOf(':', i);
            int q1 = s.indexOf('"', c + 1);
            if (q1 < 0) {
                return "配置解析失败";
            }
            int q2 = s.indexOf('"', q1 + 1);
            if (q2 < 0) {
                return "配置解析失败";
            }
            return s.substring(q1 + 1, q2);
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }

    private static List<String> recentErrors(int max) {
        List<String> out = new ArrayList<String>();
        try {
            Path f = Paths.get(PatchLog.logFilePath());
            if (!Files.exists(f)) {
                return out;
            }
            long size = Files.size(f);
            long from = Math.max(0, size - 64 * 1024);
            int len = (int) (size - from);
            if (len <= 0) {
                return out;
            }
            byte[] buf = new byte[len];
            RandomAccessFile raf = new RandomAccessFile(f.toFile(), "r");
            try {
                raf.seek(from);
                raf.readFully(buf);
            } finally {
                raf.close();
            }
            String s = new String(buf, StandardCharsets.UTF_8);
            String[] lines = s.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String l = lines[i].trim();
                if (l.contains("ERROR") || l.contains("Exception") || l.contains("NoSuchMethod")) {
                    out.add(l);
                }
            }
            while (out.size() > max) {
                out.remove(0);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
