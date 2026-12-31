package com.twinproxypatchrenderer.modui.ec;

import com.twinproxypatchrenderer.RLog;

/**
 * 顶替官方 ModUIClient 入口类里被到处引用的静态成员。
 * Logger 不用 slf4j（我们 classpath 里没有），自己实现 info/warn/debug/error + {} 占位，
 * 统一落到 RLog，这样 ModUI 的日志还是走 Renderer 原有那条线。
 */
public final class EcCtx {

    public static final String MOD_ID = "moduiclient";
    public static final EcLog LOGGER = new EcLog();

    private EcCtx() {}

    public static final class EcLog {

        public void info(String fmt, Object... args) {
            emit("I", fmt, args);
        }

        public void warn(String fmt, Object... args) {
            emit("W", fmt, args);
        }

        public void debug(String fmt, Object... args) {
            emit("D", fmt, args);
        }

        public void error(String fmt, Object... args) {
            emit("E", fmt, args);
        }

        private void emit(String lv, String fmt, Object... args) {
            String out;
            try {
                out = format(fmt, args);
            } catch (Throwable t) {
                out = String.valueOf(fmt);
            }
            RLog.info("[ModUI/" + lv + "] " + out);
        }

        private static String format(String fmt, Object... args) {
            if (fmt == null) return "null";
            if (args == null || args.length == 0) return fmt;
            StringBuilder sb = new StringBuilder(fmt.length() + 32);
            int ai = 0;
            int i = 0;
            while (i < fmt.length()) {
                int p = fmt.indexOf("{}", i);
                if (p < 0 || ai >= args.length) {
                    sb.append(fmt, i, fmt.length());
                    break;
                }
                sb.append(fmt, i, p);
                Object a = args[ai++];
                sb.append(a);
                i = p + 2;
            }
            // 多出来的参数（常见是 Throwable）补在后面
            for (; ai < args.length; ai++) {
                Object a = args[ai];
                if (a instanceof Throwable) sb.append(" | ").append(((Throwable) a).getMessage());
                else sb.append(" | ").append(a);
            }
            return sb.toString();
        }
    }
}
