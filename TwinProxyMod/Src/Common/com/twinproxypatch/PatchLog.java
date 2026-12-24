package com.twinproxypatch;

import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;

/* 独立日志：默认写到 %APPDATA%\TwinProxy\paths.ini 指定的项目根 logs */
public final class PatchLog {

    private static volatile PrintWriter writer;
    private static volatile Path logPath;
    private static volatile boolean enabled = true;
    // v1.0.7.2: 初始化失败后有限重试（每 5 秒一次），避免每行日志都做文件 stat
    private static volatile long lastInitAttempt = 0;
    private static final long INIT_RETRY_MS = 5000;

    private PatchLog() {
    }

    // v1.0.8.2: 读注入器写入的 %APPDATA%\TwinProxy\paths.ini 的 project_root
    // （与 DLL env.cpp GetProjectRoot 同一约定；反射 DLL 拿不到自身路径，靠此定位）
    // v1.1.1.3: 固定读真实用户 Roaming（user.home），不受 APPDATA 环境变量重定向影响
    public static Path projectRoot() {
        try {
            String home = System.getProperty("user.home");
            if (home != null && !home.isEmpty()) {
                Path ini = Paths.get(home, "AppData", "Roaming", "TwinProxy", "paths.ini");
                if (Files.exists(ini)) {
                    for (String line : Files.readAllLines(ini, StandardCharsets.UTF_8)) {
                        if (line.startsWith("project_root=")) {
                            String v = line.substring("project_root=".length()).trim();
                            if (!v.isEmpty()) return Paths.get(v);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** v1.2.10.0: DLL 在 exe 同目录建 Logs 后会把路径写进 logs_path.txt，Java 端跟着用同一个目录 */
    private static String logDirHint() {
        try {
            String home = System.getProperty("user.home");
            if (home != null && !home.isEmpty()) {
                Path hint = Paths.get(home, "AppData", "Roaming", "TwinProxy", "logs_path.txt");
                if (Files.exists(hint)) {
                    String v = new String(Files.readAllBytes(hint), StandardCharsets.UTF_8).trim();
                    if (!v.isEmpty()) return v;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** v1.0.8.2: 解析日志目录（显式配置 > 环境变量 > paths.ini 项目根 > 游戏目录 logs） */
    static String resolveLogDir(String configured) {
        if (configured != null && !configured.isEmpty() && !"auto".equalsIgnoreCase(configured)) {
            return configured;
        }
        String envDir = System.getenv("TWINPROXY_LOG_DIR");
        if (envDir != null && !envDir.isEmpty()) return envDir;
        String hint = logDirHint();
        if (hint != null) return hint;
        Path root = projectRoot();
        if (root != null) return root.resolve("logs").toString();
        try {
            net.fabricmc.loader.api.FabricLoader fl = net.fabricmc.loader.api.FabricLoader.getInstance();
            return fl.getGameDir().resolve("logs").toString();
        } catch (Throwable t) {
            return "logs";
        }
    }

    public static synchronized void init(String dir) {
        try {
            Path d = Paths.get(dir == null || dir.isEmpty() ? resolveLogDir("") : resolveLogDir(dir));
            Files.createDirectories(d);
            logPath = d.resolve("TwinProxyPatch.log");
            
            // 日志轮转：如果日志文件超过 1MB，就重命名成 .log.1
            if (Files.exists(logPath) && Files.size(logPath) > 1024 * 1024) {
                Path oldLog = d.resolve("TwinProxyPatch.log.1");
                Files.deleteIfExists(oldLog);
                Files.move(logPath, oldLog);
            }
            
            writer = new PrintWriter(new OutputStreamWriter(
                    Files.newOutputStream(logPath, StandardOpenOption.CREATE, StandardOpenOption.APPEND),
                    StandardCharsets.UTF_8), true);
            enabled = true;
        } catch (Exception e) {
            enabled = false;
            lastInitAttempt = System.currentTimeMillis();
        }
    }

    /** 当前日志目录，诊断文件跟日志放一起 */
    public static String logDir() {
        Path p = logPath;
        if (p != null && p.getParent() != null) return p.getParent().toString();
        return resolveLogDir("");
    }

    // v1.0.8.1: ensure 加同步,原来非同步的 ensure 在并发写日志时可能重复触发 init（重复轮转日志）
    private static synchronized void ensure() {
        if (writer == null && !enabled && System.currentTimeMillis() - lastInitAttempt >= INIT_RETRY_MS) {
            // 之前初始化失败，间隔一段时间重试一次
            PatchConfig c = PatchConfig.CURRENT;
            init(c != null && c.log != null ? c.log.path : "");
        }
    }

    public static void info(String msg) {
        write("INFO", msg);
    }

    public static void warn(String msg) {
        write("WARN", msg);
    }

    public static void error(String msg) {
        write("ERROR", msg);
    }

    /** 兼容旧调用 */
    public static void log(String msg) {
        info(msg);
    }

    private static void write(String level, String msg) {
        ensure();
        String text = msg == null ? "" : msg;
        // v1.2.0.11: 输出格式对齐 DLL 端 log_texts.cpp,
        // 时间戳到毫秒、无级别标记、英文一行 + 中文四空格缩进一行。
        // 英文由 LogTexts 的中英对照表取；查不到就只写中文一行（同 A 端"仅中文"兜底）。
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date());
        String en = LogTexts.toEnglish(text);
        boolean bilingual = LogTexts.hasCjk(text) && en != null && !en.equals(text);
        if (bilingual) {
            emit("[" + ts + "] " + en);
            emit("[" + ts + "]     " + text);
        } else {
            emit("[" + ts + "] " + text);
        }
    }

    private static void emit(String line) {
        if (enabled && writer != null) {
            synchronized (PatchLog.class) {
                writer.println(line);
            }
        }
        System.out.println(line);
    }

    public static String logFilePath() {
        ensure();
        return logPath != null ? logPath.toString() : "unknown";
    }
}
