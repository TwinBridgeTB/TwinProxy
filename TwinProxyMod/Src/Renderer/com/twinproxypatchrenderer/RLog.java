package com.twinproxypatchrenderer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

// 独立日志：跟着 DLL 的日志目录走（exe 同目录 Logs），拿不到再退 APPDATA
// v1.2.8.9: 写 UTF-8、按实际可写性选路径、常驻 writer，不再每行开关文件
public final class RLog {

    private static final Object LOCK = new Object();
    private static final ThreadLocal<SimpleDateFormat> FMT =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS"));
    private static PrintWriter W;
    private static boolean tried;

    private RLog() {}

    /** 配置里的日志目录（TwinProxy.json 的 log.path） */
    private static String cfgLogDir() {
        try {
            String appdata = System.getenv("APPDATA");
            if (appdata == null) return null;
            File cfg = new File(appdata + "\\TwinProxy\\TwinProxy.json");
            if (!cfg.isFile()) return null;
            String text = new String(java.nio.file.Files.readAllBytes(cfg.toPath()), StandardCharsets.UTF_8);
            int lg = text.indexOf("\"log\"");
            if (lg < 0) return null;
            int k = text.indexOf("\"path\"", lg);
            if (k < 0) return null;
            int c = text.indexOf(':', k);
            int q1 = c < 0 ? -1 : text.indexOf('"', c);
            int q2 = q1 < 0 ? -1 : text.indexOf('"', q1 + 1);
            if (q2 < 0) return null;
            String v = text.substring(q1 + 1, q2);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < v.length(); i++) {
                char ch = v.charAt(i);
                if (ch == '\\' && i + 1 < v.length()) sb.append(v.charAt(++i));
                else sb.append(ch);
            }
            return sb.length() < 3 ? null : sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** v1.2.10.0: DLL 写下的日志目录，一行绝对路径 */
    private static String dllLogDir() {
        try {
            String appdata = System.getenv("APPDATA");
            if (appdata == null) return null;
            File hint = new File(appdata + "\\TwinProxy\\logs_path.txt");
            if (!hint.isFile()) return null;
            byte[] raw = java.nio.file.Files.readAllBytes(hint.toPath());
            String v = new String(raw, StandardCharsets.UTF_8).trim();
            // 老版本 DLL 按 GBK 写，中文路径解出来是替换符，退回 GBK 再解一次
            if (v.indexOf('\uFFFD') >= 0)
                v = new String(raw, java.nio.charset.Charset.forName("GBK")).trim();
            return v.isEmpty() ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }

    private static PrintWriter writer() {
        if (tried) return W;
        tried = true;
        String appdata = System.getenv("APPDATA");
        String dllDir = cfgLogDir();
        if (dllDir == null) dllDir = dllLogDir();
        String[] cand = {
                dllDir == null ? null : dllDir + "\\render.log",
                appdata == null ? null : appdata + "\\TwinProxy\\logs\\render.log"
        };
        for (String p : cand) {
            if (p == null) continue;
            try {
                File f = new File(p);
                File dir = f.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                W = new PrintWriter(new OutputStreamWriter(
                        new FileOutputStream(f, true), StandardCharsets.UTF_8), true);
                return W;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static void info(String msg) {
        String line = "[" + FMT.get().format(new Date()) + "] " + msg;
        System.out.println(line);
        synchronized (LOCK) {
            PrintWriter w = writer();
            if (w == null) return;
            try {
                w.println(line);
                w.flush();
            } catch (Throwable ignored) {
            }
        }
    }
}
