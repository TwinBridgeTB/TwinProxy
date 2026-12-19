package com.twinproxypatch;

/* 翻译表实现类：构建后 class 被替换成 tpx/ 下的密文，运行时由 EncLoader 解出。 */
public final class TranslationC {

    private TranslationC() {
    }

    public static String translateKick(String raw) {
        if (raw == null) {
            return "未知原因";
        }
        String s = raw.toLowerCase();
        if (s.contains("not whitelisted")) {
            return "你不在服务器的白名单中";
        }
        if (s.contains("whitelist")) {
            return "服务器开启了白名单，你不在其中";
        }
        if (s.contains("banned")) {
            return "你已被服务器封禁";
        }
        if (s.contains("kicked by an operator") || s.contains("kicked by operator")) {
            return "你已被管理员踢出";
        }
        if (s.contains("too many players") || s.contains("server is full")) {
            return "服务器已满，无法进入";
        }
        if (s.contains("invalid session")) {
            return "会话无效（请重启游戏或重新登录）";
        }
        if (s.contains("outdated client")) {
            return "客户端版本过旧，与服务器不兼容";
        }
        if (s.contains("outdated server")) {
            return "服务器版本过旧";
        }
        if (s.contains("timed out") || s.contains("timeout")) {
            return "连接超时（服务器无响应）";
        }
        if (s.contains("internal exception")) {
            return "连接异常中断（网络不稳定）";
        }
        if (s.contains("connection lost") || s.contains("connection closed")) {
            return "与服务器的连接已丢失";
        }
        if (s.contains("unexpectedly")) {
            return "连接意外断开";
        }
        if (s.contains("forge") || s.contains("neoforge")) {
            return "服务器端模组校验失败（Forge/NeoForge 握手被拒）";
        }
        if (s.contains("modded") && s.contains("reject")) {
            return "服务器拒绝了模组客户端握手";
        }
        if (s.contains("denied")) {
            return "服务器拒绝了连接";
        }
        if (s.contains("disconnected")) {
            return "连接已断开";
        }
        return raw;
    }
}
