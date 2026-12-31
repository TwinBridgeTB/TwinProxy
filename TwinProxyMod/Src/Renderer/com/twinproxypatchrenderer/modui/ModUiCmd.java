package com.twinproxypatchrenderer.modui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/**
 * 增量 UI 命令。逐条对齐 ModUIClient 的 ui/command/UICommandProcessor.java（36 条）。
 * <p>
 * 服务端格式是 MsgPack map：{"command": "...", "bodyName": "元素名", "value": ...}
 * 早期版本这里读的是 type/element，字段名对不上，整批命令会被当成 unknown 丢掉。
 */
public final class ModUiCmd {

    private static int nCmd, nUnknown;
    private static String lastUnknown = "";

    private ModUiCmd() {}

    public static void apply(ModUiTree tree, String uiName, List<?> commands) {
        if (tree == null || commands == null) return;
        boolean layout = false;
        for (Object o : commands) {
            if (o == null) continue;
            try {
                String name, body;
                Object val;
                if (o instanceof Map) {
                    Map<?, ?> m = (Map<?, ?>) o;
                    name = str(first(m, "command", "type"));
                    body = str(first(m, "bodyName", "element"));
                    val = m.get("value");
                } else if (o instanceof JsonObject) {
                    JsonObject j = (JsonObject) o;
                    name = j.has("command") ? j.get("command").getAsString()
                            : (j.has("type") ? j.get("type").getAsString() : null);
                    body = j.has("bodyName") ? j.get("bodyName").getAsString()
                            : (j.has("element") ? j.get("element").getAsString() : null);
                    val = j.has("value") ? j.get("value") : null;
                } else if (o instanceof List) {
                    List<?> c = (List<?>) o;
                    if (c.isEmpty()) continue;
                    name = str(c.get(0));
                    body = c.size() > 1 ? str(c.get(1)) : null;
                    val = c.size() > 2 ? c.get(2) : null;
                } else {
                    continue;
                }
                if (name == null) continue;
                if (apply1(tree, name, body, val)) layout = true;
            } catch (Throwable t) {
                nUnknown++;
            }
        }
        if (layout) tree.markLayoutDirty();
    }

    private static Object first(Map<?, ?> m, String a, String b) {
        Object v = m.get(a);
        return v != null ? v : m.get(b);
    }

    /** 返回 true 表示需要重排（结构或布局变了） */
    private static boolean apply1(ModUiTree tree, String cmd, String target, Object val) {
        if (cmd == null) return false;

        // 这几条不针对具体元素
        switch (cmd) {
            case "CloseStackUI":
                tree.requestClose();
                nCmd++;
                return false;
            case "AddElement":
                if (val != null) {
                    ModUiNode n = tree.addElementFromJson(val);
                    nCmd++;
                    return n != null;
                }
                return false;
            case "RemoveElement":
                if (target != null) {
                    nCmd++;
                    return tree.removeElementByName(target);
                }
                return false;
            case "AddAnimations":
                if (target != null && val != null) {
                    ModUiNode el = tree.find(target);
                    if (el != null) {
                        el.animJson = asString(val);
                        nCmd++;
                    }
                }
                return false;
            case "RefreshDraggableBoundary":
                return refreshDraggable(tree, val);
            default:
                break;
        }

        ModUiNode el = tree.find(target);
        if (el == null) {
            nUnknown++;
            lastUnknown = cmd + "/" + target;
            return false;
        }
        nCmd++;

        switch (cmd) {
            // ---- 可见 / 层级 / 透明度 ----
            case "SetVisible":
                el.visible = asBool(val, true);
                return false;
            case "SetAlpha":
                el.alpha = (float) asDouble(val, 1);
                return false;
            case "SetLayer":
                el.layer = (int) asDouble(val, 0);
                return false;

            // ---- 文字 ----
            case "SetText":
                el.text = asString(val);
                return true;
            case "SetTextColor":
                return textColor(el, val);
            case "SetFontSize":
                el.fontSize = (float) asDouble(val, 1);
                return false;
            case "SetTextAlignment":
                el.textAlignment = asString(val);
                return false;

            // ---- 位置 / 尺寸 ----
            case "SetPosition": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.posX = asString(p.get(0));
                el.posY = asString(p.get(1));
                return true;
            }
            case "SetSize": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.sizeX = asString(p.get(0));
                el.sizeY = asString(p.get(1));
                return true;
            }
            case "SetMaxSize": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.maxW = (float) asDouble(p.get(0), -1);
                el.maxH = (float) asDouble(p.get(1), -1);
                return true;
            }
            case "SetMinSize": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.minW = (float) asDouble(p.get(0), -1);
                el.minH = (float) asDouble(p.get(1), -1);
                return true;
            }
            case "SetAnchorFrom":
                el.anchorFrom = asString(val);
                return true;
            case "SetAnchorTo":
                el.anchorTo = asString(val);
                return true;

            // ---- 图片 / 精灵 ----
            case "SetSprite":
                el.spritePath = asString(val);
                return false;
            case "SetTextureUrl": {
                String raw = asString(val);
                int sep = raw.indexOf(';');
                if (sep >= 0) {
                    // 官方格式 cacheKey;url，前半是缓存键，丢了就会按 url 重新算键、磁盘缓存永远命中不了
                    el.textureCacheKey = raw.substring(0, sep);
                    el.textureUrl = raw.substring(sep + 1);
                } else {
                    el.textureUrl = raw;
                    el.textureCacheKey = ModUiTexture.deriveCacheKey(raw, null);
                }
                return false;
            }
            case "SetSpriteColor": {
                List<?> p = asList(val);
                if (p.size() < 3) return false;
                el.sprR = (float) asDouble(p.get(0), 1);
                el.sprG = (float) asDouble(p.get(1), 1);
                el.sprB = (float) asDouble(p.get(2), 1);
                el.hasSpriteColor = true;
                return false;
            }
            case "SetUV": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.uvX = (float) asDouble(p.get(0), 0);
                el.uvY = (float) asDouble(p.get(1), 0);
                return false;
            }
            case "SetUVSize": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.uvW = (float) asDouble(p.get(0), 1);
                el.uvH = (float) asDouble(p.get(1), 1);
                return false;
            }

            // ---- 按钮四态 ----
            case "SetButtonDefault":
                el.btnDefault = asString(val);
                return false;
            case "SetButtonHover":
                el.btnHover = asString(val);
                return false;
            case "SetButtonPressed":
                el.btnPressed = asString(val);
                return false;
            case "SetButtonLabel":
                el.btnLabel = asString(val);
                if (el.btnLabel != null && !el.btnLabel.isEmpty()) el.text = el.btnLabel;
                return true;

            // ---- 裁剪 ----
            case "SetClip":
                el.clip = asBool(val, false);
                return false;
            case "SetClipOffset": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.clipOffX = (float) asDouble(p.get(0), 0);
                el.clipOffY = (float) asDouble(p.get(1), 0);
                return false;
            }

            // ---- 旋转 ----
            case "SetRotateAngle":
                el.rotAngle = (float) asDouble(val, 0);
                return false;
            case "Rotate":
                el.rotAngle += (float) asDouble(val, 0);
                return false;
            case "SetRotatePivot": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.rotPivotX = (float) asDouble(p.get(0), 0.5);
                el.rotPivotY = (float) asDouble(p.get(1), 0.5);
                return false;
            }

            // ---- 滚动 ----
            case "SetScrollContentSize": {
                List<?> p = asList(val);
                if (p.size() < 2) return false;
                el.scrollContentX = asString(p.get(0));
                el.scrollContentY = asString(p.get(1));
                return true;
            }
            case "SetScrollViewPos":
                el.scrollOffset = (float) asDouble(val, 0);
                return true;
            case "SetScrollViewPercentValue":
                el.scrollPercent = (int) asDouble(val, 0);
                return true;

            // ---- 纸娃娃 ----
            case "RenderEntity":
                el.paperDoll = val == null ? null : asString(val);
                return false;

            default:
                nUnknown++;
                lastUnknown = cmd;
                return false;
        }
    }

    private static boolean textColor(ModUiNode el, Object val) {
        List<?> p = asList(val);
        if (p.size() < 3) return false;
        int r = clamp255(asDouble(p.get(0), 1) * 255);
        int g = clamp255(asDouble(p.get(1), 1) * 255);
        int b = clamp255(asDouble(p.get(2), 1) * 255);
        int a = p.size() > 3 ? clamp255(asDouble(p.get(3), 1) * 255) : 255;
        el.color = (a << 24) | (r << 16) | (g << 8) | b;
        el.hasColor = true;
        return false;
    }

    private static int clamp255(double v) {
        int i = (int) Math.round(v);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static boolean refreshDraggable(ModUiTree tree, Object val) {
        if (val instanceof JsonObject) {
            JsonObject o = (JsonObject) val;
            String nm = o.has("draggableName") ? o.get("draggableName").getAsString() : null;
            ModUiNode el = nm == null ? null : tree.find(nm);
            if (el == null) return false;
            if (o.has("draggablePosition")) {
                JsonObject pos = o.getAsJsonObject("draggablePosition");
                el.dragPosX = pos.has("x") ? pos.get("x").getAsFloat() : 0;
                el.dragPosY = pos.has("y") ? pos.get("y").getAsFloat() : 0;
                el.hasDragPos = true;
            }
            if (o.has("draggableBoundary")) {
                JsonObject b = o.getAsJsonObject("draggableBoundary");
                el.dragMinX = b.has("minX") ? b.get("minX").getAsFloat() : 0;
                el.dragMaxX = b.has("maxX") ? b.get("maxX").getAsFloat() : 0;
                el.dragMinY = b.has("minY") ? b.get("minY").getAsFloat() : 0;
                el.dragMaxY = b.has("maxY") ? b.get("maxY").getAsFloat() : 0;
                el.dragCustomBoundary = true;
            } else {
                el.dragCustomBoundary = false;
            }
            nCmd++;
            return true;
        }
        if (val instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) val;
            String nm = str(m.get("draggableName"));
            ModUiNode el = nm == null ? null : tree.find(nm);
            if (el == null) return false;
            Object pos = m.get("draggablePosition");
            if (pos instanceof Map) {
                Map<?, ?> pm = (Map<?, ?>) pos;
                el.dragPosX = (float) asDouble(pm.get("x"), 0);
                el.dragPosY = (float) asDouble(pm.get("y"), 0);
                el.hasDragPos = true;
            }
            Object bd = m.get("draggableBoundary");
            if (bd instanceof Map) {
                Map<?, ?> bm = (Map<?, ?>) bd;
                el.dragMinX = (float) asDouble(bm.get("minX"), 0);
                el.dragMaxX = (float) asDouble(bm.get("maxX"), 0);
                el.dragMinY = (float) asDouble(bm.get("minY"), 0);
                el.dragMaxY = (float) asDouble(bm.get("maxY"), 0);
                el.dragCustomBoundary = true;
            } else {
                el.dragCustomBoundary = false;
            }
            nCmd++;
            return true;
        }
        return false;
    }

    // ---------- 取值工具 ----------

    private static List<?> asList(Object o) {
        if (o instanceof List) return (List<?>) o;
        if (o instanceof JsonArray) {
            JsonArray a = (JsonArray) o;
            java.util.List<Object> out = new java.util.ArrayList<>(a.size());
            for (JsonElement e : a) out.add(e);
            return out;
        }
        return java.util.Collections.emptyList();
    }

    private static String str(Object o) {
        if (o == null) return null;
        if (o instanceof String) return (String) o;
        if (o instanceof byte[]) return new String((byte[]) o, java.nio.charset.StandardCharsets.UTF_8);
        return String.valueOf(o);
    }

    private static String asString(Object o) {
        if (o == null) return "";
        if (o instanceof String) return (String) o;
        if (o instanceof byte[]) return new String((byte[]) o, java.nio.charset.StandardCharsets.UTF_8);
        if (o instanceof JsonElement) {
            try {
                return ((JsonElement) o).getAsString();
            } catch (Throwable t) {
                return ((JsonElement) o).toString();
            }
        }
        return String.valueOf(o);
    }

    private static boolean asBool(Object o, boolean def) {
        try {
            if (o instanceof Boolean) return (Boolean) o;
            if (o instanceof String) return Boolean.parseBoolean((String) o);
            if (o instanceof JsonElement) return ((JsonElement) o).getAsBoolean();
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static double asDouble(Object o, double def) {
        try {
            if (o instanceof Number) return ((Number) o).doubleValue();
            if (o instanceof JsonElement) return ((JsonElement) o).getAsDouble();
            if (o instanceof String) return Double.parseDouble((String) o);
        } catch (Throwable ignored) {
        }
        return def;
    }

    public static String stat() {
        return "cmd=" + nCmd + " unknown=" + nUnknown
                + (lastUnknown.isEmpty() ? "" : " lastUnknown=" + lastUnknown);
    }
}
