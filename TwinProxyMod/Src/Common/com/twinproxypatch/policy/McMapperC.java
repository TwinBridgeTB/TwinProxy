package com.twinproxypatch.policy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/* 映射表实现类：构建后 class 换成 tpx/ 密文，由 EncLoader 运行时解出。 */
public final class McMapperC {

    private static final Map<String, String> M = new HashMap<>();

    static {
        // ── 类名（intermediary） ──
        // v1.1.2.5: 已用 1.21.8 / 1.21.11 两份官方 intermediary（tiny v1）逐项核对，
        // 下列类名在两版中完全一致,intermediary 本身就是跨版本稳定的命名空间，
        // 所以不需要"第二套映射"，需要修的是原表里填错的值。
        M.put("connection", "net/minecraft/class_2535");
        M.put("decoder", "net/minecraft/class_9136");
        // v1.1.2.5 修正：原值 class_2543 在两版中都是 0 方法的空壳，
        // 真正携带 decodeOuter 签名 (ChannelHandlerContext,ByteBuf,List)V 的是 class_2528（method_10735）。
        M.put("decoder_outer", "net/minecraft/class_2528");
        M.put("config_listener", "net/minecraft/class_8674");
        M.put("disconnect_screen", "net/minecraft/class_419");
        M.put("minecraft", "net/minecraft/class_310");
        // v1.1.2.5 修正：registry / tags 处理器原来错挂在 config_listener(class_8674) 上，
        // 但 class_8674 只有 method_52797(class_8710)，不含 method_52795 / method_11126，
        // 导致 editConfig 的两个分支在 1.21.8 与 1.21.11 上都从未命中（死代码）。
        M.put("registry_handler", "net/minecraft/class_8732");   // method_52795 (class_8734)V
        M.put("tags_handler", "net/minecraft/class_8705");       // method_11126 (class_2790)V
        // ── 方法名 ──
        M.put("method_read_packet_id", "method_53016");
        M.put("method_decode_body", "method_56425");
        // v1.1.5.0: 上行 A→B 改写落点。1.21.11 里 PacketEncoder(class_2545) 自己不写包 ID，
        // 整包由 ProtocolInfo.codec（class_9136）一起编码：先 type→id 存局部槽，再 writeVarInt。
        // 所以要改的是 class_9136 的 encode（method_56426），不是 class_2545.method_10838。
        M.put("method_codec_encode", "method_56426");
        M.put("method_send_packet", "method_56347");
        M.put("method_table_codec", "comp_2236");
        M.put("method_entry_codec", "comp_2228");
        M.put("method_entry_type", "comp_2229");
        M.put("method_decoder_decode", "decode");
        M.put("method_on_pipeline", "method_53859");
        M.put("method_on_registry_data", "method_52795");
        M.put("method_on_update_tags", "method_11126");
        M.put("method_tick", "method_1574");
        // ── 字段名 ──
        M.put("field_packet_table", "field_48536");
        // v1.0.8.6: 内层 PacketDecoder（class_9136）的包 Entry 表（List）。
        // Hook.decode 主路径此前硬编码 field_48578，与"映射表外置可覆盖"设计
        // 自相矛盾,版本升级时改 JSON 即可，不再改源码。
        M.put("field_entry_table", "field_48578");
        // ── 描述符（v1.1.2.5 外置，原来硬编码在 AgentTransformer 里） ──
        // 这两条 desc 含 MC 类型，是真正会随版本漂移的部分；核对 1.21.8 / 1.21.11
        // 两版完全一致，但外置后版本升级只改 JSON，无需重编。
        M.put("desc_registry_data", "(Lnet/minecraft/class_8734;)V");
        M.put("desc_update_tags", "(Lnet/minecraft/class_2790;)V");
        // ── EC ModUI 上行（1.3.5.3）──
        // class_8711 是「未知通道 payload」，只有 Identifier、不带字节，write 是空的。
        // B 端能发靠 UnknownPayloadWriteMixin；A 端没有 mixin，改这里改它的静态 write，
        // 让字节从 ModUiUplink 的队列补进去，否则 A 发出去的 payload 永远是空包。
        M.put("discarded_payload", "net/minecraft/class_8711");
        M.put("method_payload_write", "method_56493");
        M.put("method_payload_id", "comp_1678");
        M.put("method_write_bytes", "method_10813");
    }

    private McMapperC() {
    }

    /** 取映射值；未知键返回键本身（安全兜底，避免返回空导致 hook 永久失配） */
    public static String get(String key) {
        return M.getOrDefault(key, key);
    }

    /** className 是否等于指定键映射出的类名（transform 匹配用） */
    public static boolean matches(String className, String key) {
        return className != null && className.equals(M.getOrDefault(key, key));
    }

    /** 外部 JSON 覆盖（twinproxypatch-mappings.json: {"mappings":{...}}）；空值忽略 */
    public static void applyOverrides(Map<String, String> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : overrides.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue().trim().isEmpty()) {
                continue;
            }
            M.put(e.getKey().trim(), e.getValue().trim());
        }
    }

    /* 从配置目录加载映射覆盖文件（twinproxypatch-mappings.json）。 */
    public static void loadFromFile(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Path f = dir.resolve("twinproxypatch-mappings.json");
            if (!Files.exists(f)) {
                return;
            }
            String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (root == null || !root.has("mappings") || !root.get("mappings").isJsonObject()) {
                return;
            }
            JsonObject ms = root.getAsJsonObject("mappings");
            Map<String, String> ov = new HashMap<>();
            for (Map.Entry<String, com.google.gson.JsonElement> e : ms.entrySet()) {
                ov.put(e.getKey(), e.getValue().getAsString());
            }
            applyOverrides(ov);
            System.out.println("[TwinProxyPatch] mappings override loaded: " + ov.size() + " keys <- " + f);
        } catch (Throwable t) {
            System.out.println("[TwinProxyPatch] mappings override load skipped: " + t);
        }
    }
}
