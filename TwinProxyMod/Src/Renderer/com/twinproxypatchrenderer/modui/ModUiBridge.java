package com.twinproxypatchrenderer.modui;

import com.twinproxypatchrenderer.RLog;

/**
 * Patch 侧把 custom_payload 的原始字节丢进来，这里负责认通道、解事件、更新树。
 * Patch→Renderer 走反射，所以只暴露静态方法，参数只收 byte[]。
 */
public final class ModUiBridge {

    /** EC 在 A 端用的通道名（Floodgate 命名空间） */
    public static final String CH_EC = "floodgate:netease";
    /** 官方 ModUIClient 的通道名 */
    public static final String CH_MODUI = "moduiclient:data";
    /** 规格声明通道，只有 {"specVersion":1,...}，不用渲染 */
    public static final String CH_SPEC = "vv:mod_details";
    /** 实体映射表，给纸娃娃用，先只计数 */
    public static final String CH_MAPPING = "netease_bridge:entity_mapping";

    private static int nEc, nSpec, nMap, nOther, nFail;

    private ModUiBridge() {}

    /**
     * @param channel 通道名（已解好）
     * @param body   通道名之后的负载
     */
    public static void ingest(String channel, byte[] body) {
        try {
            ingest0(channel, body);
        } catch (Throwable t) {
            nFail++;
            RLog.info("ModUI 解包异常 " + channel + ": " + t);
        }
    }

    private static void ingest0(String channel, byte[] body) {
        if (channel == null) return;
        if (CH_SPEC.equals(channel)) {
            nSpec++;
            return;
        }
        if (CH_MAPPING.equals(channel)) {
            nMap++;
            return;
        }

        byte[] payload = body;
        if (CH_MODUI.equals(channel)) {
            // 官方格式：int type 在前（0 CONFIRM / 1 PY_RPC / 2 ENTITY_MAPPING）
            if (body == null || body.length < 4) return;
            int type = ((body[0] & 0xFF) << 24) | ((body[1] & 0xFF) << 16)
                    | ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
            if (type == 0) {
                RLog.info("ModUI 握手确认");
                return;
            }
            if (type == 2) {
                nMap++;
                return;
            }
            payload = new byte[body.length - 4];
            System.arraycopy(body, 4, payload, 0, payload.length);
            nEc++;
            dispatch(payload);
            return;
        }

        if (CH_EC.equals(channel)) {
            // EC 直发：体就是 MsgPack，没有 type 前缀
            nEc++;
            dispatch(payload);
            return;
        }
        nOther++;
    }

    private static void dispatch(byte[] payload) {
        ModUiCodec.Event ev = ModUiCodec.parse(payload);
        if (ev == null || !ev.isKnown()) return;
        ModUiHud.get().onEvent(ev);
        RLog.info("ModUI 事件 " + ev.name
                + (ev.uiJson != null ? " json=" + ev.uiJson.length() : "")
                + (ev.commandList != null ? " cmd=" + ev.commandList.size() : ""));
    }

    public static String stat() {
        return "ec=" + nEc + " spec=" + nSpec + " map=" + nMap + " other=" + nOther + " fail=" + nFail;
    }

    public static void reset() {
        nEc = nSpec = nMap = nOther = nFail = 0;
    }
}
