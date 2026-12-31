package com.twinproxypatchrenderer.modui;

import java.util.List;
import java.util.Map;

/**
 * EC ModUI 的 PY_RPC 解码，对齐 EaseCation/ModUIClient 的 protocol/PyRpcCodec.java。
 *
 * S2C 结构（MsgPack）：
 *   ["ModEventS2C", ["ECNukkitClientMod", "ECNukkitClientSystem", 事件名, 事件数据], nil]
 *
 * 四个事件：
 *   ResponseHudNodeDataEvent    HUD 树初始化     -> uiJson
 *   RequestCreateStackNodeEvent 开弹窗界面       -> uiJson
 *   RequestControlNodeEvent     增量改界面       -> uiName + commandList
 *   RequestRemoveStackNodeEvent 关弹窗
 */
public final class ModUiCodec {

    public static final String MOD_NAME = "ECNukkitClientMod";
    public static final String SYS_NAME = "ECNukkitClientSystem";

    public static final String EV_HUD_INIT = "ResponseHudNodeDataEvent";
    public static final String EV_STACK_CREATE = "RequestCreateStackNodeEvent";
    public static final String EV_CONTROL = "RequestControlNodeEvent";
    public static final String EV_STACK_CLOSE = "RequestRemoveStackNodeEvent";

    public static final class Event {
        public String mod;
        public String system;
        public String name;
        public String uiJson;
        public String uiName;
        public List<?> commandList;

        public boolean isKnown() {
            if (name == null) return false;
            return name.equals(EV_HUD_INIT) || name.equals(EV_STACK_CREATE)
                    || name.equals(EV_CONTROL) || name.equals(EV_STACK_CLOSE);
        }

        @Override
        public String toString() {
            return "Event{" + name + " ui=" + uiName + " json=" + (uiJson == null ? 0 : uiJson.length()) + "}";
        }
    }

    private ModUiCodec() {}

    /** 解一个 PY_RPC 包体，失败返回 null */
    public static Event parse(byte[] body) {
        Object root;
        try {
            root = MsgPackLite.unpack(body);
        } catch (Throwable t) {
            return null;
        }
        if (!(root instanceof List)) return null;
        List<?> top = (List<?>) root;
        if (top.size() < 2) return null;
        Object tag = top.get(0);
        String kind = tag instanceof String ? (String) tag : (tag instanceof byte[] ? utf8((byte[]) tag) : null);
        if (!"ModEventS2C".equals(kind)) return null;
        Object pObj = top.get(1);
        if (!(pObj instanceof List)) return null;
        List<?> params = (List<?>) pObj;
        if (params.size() < 4) return null;

        Event ev = new Event();
        ev.mod = asString(params.get(0));
        ev.system = asString(params.get(1));
        ev.name = asString(params.get(2));
        Object data = params.get(3);

        if (data instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) data;
            ev.uiJson = asString(m.get("uiJson"));
            ev.uiName = asString(m.get("uiName"));
            Object cl = m.get("commandList");
            if (cl instanceof List) ev.commandList = (List<?>) cl;
        }
        return ev;
    }

    private static String asString(Object o) {
        if (o == null) return null;
        if (o instanceof String) return (String) o;
        if (o instanceof byte[]) return utf8((byte[]) o);
        return String.valueOf(o);
    }

    private static String utf8(byte[] b) {
        try {
            return new String(b, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
