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

    /** v1.2.10.0: DLL 写下的日志目录，一行绝对路径 */
    private static String dllLogDir() {
        try {
            String appdata = System.getenv("APPDATA");
            if (appdata == null) return null;
            File hint = new File(appdata + "\\TwinProxy\\logs_path.txt");
            if (!hint.isFile()) return null;
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(hint), StandardCharsets.UTF_8));
            try {
                String line = r.readLine();
                return line == null || line.trim().isEmpty() ? null : line.trim();
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static PrintWriter writer() {
        if (tried) return W;
        tried = true;
        String appdata = System.getenv("APPDATA");
        String dllDir = dllLogDir();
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
