package com.twinproxypatchrenderer.modui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * EC ModUI 的元素树 + 布局解算，对齐 ModUIClient 的 ui/UITree.java 与 ui/layout/。
 *
 * 布局公式（LayoutEngine 注释原文）：
 *   finalX = parent.anchorTo.x * parent.w - element.anchorFrom.x * element.w + position.x
 *   finalY = parent.anchorTo.y * parent.h - element.anchorFrom.y * element.h + position.y
 *
 * uiJson 是扁平数组，每个对象带 parentNode（"/" 或 "&/" 表示根，其余按名字找父）。
 */
public final class ModUiTree {

    public final ModUiNode root = new ModUiNode();
    private final Map<String, ModUiNode> byName = new HashMap<>();

    public ModUiTree() {
        root.name = "/";
        root.type = "root";
        byName.put("/", root);
    }

    /** 从 uiJson 重建整棵树 */
    public boolean initFromJson(String json) {
        if (json == null || json.isEmpty()) return false;
        JsonArray arr;
        try {
            JsonElement e = JsonParser.parseString(json);
            if (e == null || !e.isJsonArray()) return false;
            arr = e.getAsJsonArray();
        } catch (Throwable t) {
            return false;
        }

        root.children.clear();
        byName.clear();
        byName.put("/", root);

        int added = 0;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            try {
                JsonObject o = el.getAsJsonObject();
                ModUiNode n = ModUiNode.fromJson(o);
                String pn = n.parentNode;
                ModUiNode parent;
                if (pn == null || pn.isEmpty() || "/".equals(pn) || "&/".equals(pn)) {
                    parent = root;
                } else {
                    parent = byName.get(pn);
                    if (parent == null) parent = root;
                }
                n.parent = parent;
                parent.children.add(n);
                if (!n.name.isEmpty()) byName.put(n.name, n);
                added++;
            } catch (Throwable ignored) {
            }
        }
        return added > 0;
    }

    public ModUiNode find(String name) {
        return name == null ? null : byName.get(name);
    }

    // ---- 增量命令用到的结构修改 ----

    private boolean layoutDirty;
    private boolean closeRequested;

    public void markLayoutDirty() {
        layoutDirty = true;
    }

    /** 取走脏标记（拿一次就清） */
    public boolean consumeLayoutDirty() {
        boolean d = layoutDirty;
        layoutDirty = false;
        return d;
    }

    /** CloseStackUI：服务端要让这层 UI 关掉 */
    public void requestClose() {
        closeRequested = true;
    }

    public boolean consumeCloseRequested() {
        boolean c = closeRequested;
        closeRequested = false;
        return c;
    }

    /** AddElement：value 可能是 JsonObject，也可能是它的 JSON 文本 */
    public ModUiNode addElementFromJson(Object val) {
        JsonObject o = null;
        try {
            if (val instanceof JsonObject) {
                o = (JsonObject) val;
            } else if (val instanceof Map) {
                o = new com.google.gson.Gson().toJsonTree(val).getAsJsonObject();
            } else {
                String s = String.valueOf(val);
                if (!s.startsWith("{")) return null;
                o = JsonParser.parseString(s).getAsJsonObject();
            }
        } catch (Throwable t) {
            return null;
        }
        if (o == null) return null;
        ModUiNode n;
        try {
            n = ModUiNode.fromJson(o);
        } catch (Throwable t) {
            return null;
        }
        String pn = n.parentNode;
        ModUiNode parent = (pn == null || pn.isEmpty() || "/".equals(pn) || "&/".equals(pn))
                ? root : byName.get(pn);
        if (parent == null) parent = root;
        n.parent = parent;
        parent.children.add(n);
        if (n.name != null && !n.name.isEmpty()) byName.put(n.name, n);
        return n;
    }

    public boolean removeElementByName(String name) {
        ModUiNode n = name == null ? null : byName.get(name);
        if (n == null || n == root || n.parent == null) return false;
        n.parent.children.remove(n);
        dropSubtree(n);
        return true;
    }

    private void dropSubtree(ModUiNode n) {
        for (ModUiNode c : new ArrayList<>(n.children)) dropSubtree(c);
        if (n.name != null && !n.name.isEmpty()) byName.remove(n.name);
        n.children.clear();
        n.parent = null;
    }

    public int count() {
        return byName.size() - 1;
    }

    /** 全树解算：尺寸自顶向下，位置再自顶向下 */
    public void layout(int screenW, int screenH) {
        root.rx = 0;
        root.ry = 0;
        root.rw = screenW;
        root.rh = screenH;
        resolveSize(root);
        resolvePos(root);
    }

    private void resolveSize(ModUiNode n) {
        // 父的尺寸已经算好，孩子按父算，不能拿孩子自己的（那时还是 0）
        float parentW = n.rw > 0 ? n.rw : root.rw;
        float parentH = n.rh > 0 ? n.rh : root.rh;
        for (ModUiNode c : n.children) {
            c.rw = size(c.sizeX, parentW, c, 'w', 0);
            c.rh = size(c.sizeY, parentH, c, 'h', 0);
        }
        for (ModUiNode c : n.children) resolveSize(c);

        // 第二遍：依赖孩子统计的（%c / %cm）重算
        boolean needsChildren = hasFollow(n.sizeX, 'c') || hasFollow(n.sizeY, 'c');
        if (needsChildren && n != root) {
            float cw = 0, ch = 0, maxW = 0, maxH = 0;
            for (ModUiNode c : n.children) {
                cw = Math.max(cw, c.rx + c.rw);
                ch = Math.max(ch, c.ry + c.rh);
                maxW = Math.max(maxW, c.rw);
                maxH = Math.max(maxH, c.rh);
            }
            n.rw = size(n.sizeX, parentW, n, 'w', 0, cw, maxW);
            n.rh = size(n.sizeY, parentH, n, 'h', 0, ch, maxH);
            for (ModUiNode c : n.children) {
                c.rw = size(c.sizeX, n.rw, c, 'w', 0);
                c.rh = size(c.sizeY, n.rh, c, 'h', 0);
                resolveSize(c);
            }
        }
    }

    private void resolvePos(ModUiNode n) {
        for (ModUiNode c : n.children) {
            // 网易语义：anchorFrom = 父上的参考点，anchorTo = 孩子自身的参考点
            float fx = anchorX(c.anchorFrom) * n.rw - anchorX(c.anchorTo) * c.rw + pos(c.posX, n.rw, c, 'w');
            float fy = anchorY(c.anchorFrom) * n.rh - anchorY(c.anchorTo) * c.rh + pos(c.posY, n.rh, c, 'h');
            c.rx = n.rx + fx;
            c.ry = n.ry + fy;
            resolvePos(c);
        }
    }

    private static boolean hasFollow(String expr, char tag) {
        if (expr == null) return false;
        String e = expr.trim();
        int i = e.indexOf('%');
        if (i < 0) return false;
        String suffix = e.substring(i + 1).trim();
        return !suffix.isEmpty() && suffix.charAt(0) == tag;
    }

    /** 解一个尺寸表达式 */
    private float size(String expr, float parent, ModUiNode self, char axis, float siblingRef) {
        return size(expr, parent, self, axis, siblingRef, 0, 0);
    }

    private float size(String expr, float parent, ModUiNode self, char axis, float siblingRef,
                       float childrenTotal, float childrenMax) {
        if (expr == null || expr.isEmpty() || "default".equalsIgnoreCase(expr)) return 0;
        String v = expr.trim().replaceAll("\\s*\\+\\s*", "+").replaceAll("\\s*-\\s*", "+-");
        float total = 0;
        for (String part : v.split("\\+")) {
            part = part.trim();
            if (part.isEmpty()) continue;
            int pi = part.indexOf('%');
            if (pi >= 0) {
                float pct;
                try {
                    pct = Float.parseFloat(part.substring(0, pi).trim()) / 100f;
                } catch (Throwable t) {
                    continue;
                }
                String suffix = part.substring(pi + 1).trim();
                float base = parent;
                if (suffix.startsWith("c")) {
                    base = suffix.startsWith("cm") ? childrenMax : childrenTotal;
                } else if (suffix.startsWith("sm")) {
                    base = siblingRef > 0 ? siblingRef : (axis == 'w' ? parent : parent);
                }
                total += pct * base;
            } else {
                try {
                    String num = part;
                    if (num.endsWith("px")) num = num.substring(0, num.length() - 2).trim();
                    total += Float.parseFloat(num);
                } catch (Throwable ignored) {
                }
            }
        }
        return total;
    }

    private float pos(String expr, float parent, ModUiNode self, char axis) {
        return size(expr, parent, self, axis, 0);
    }

    static float anchorX(String a) {
        if (a == null) return 0f;
        switch (a.toLowerCase().replace('-', '_')) {
            case "top_middle": case "center": case "bottom_middle": return 0.5f;
            case "top_right": case "right_middle": case "bottom_right": return 1f;
            default: return 0f;
        }
    }

    static float anchorY(String a) {
        if (a == null) return 0f;
        switch (a.toLowerCase().replace('-', '_')) {
            case "left_middle": case "center": case "right_middle": return 0.5f;
            case "bottom_left": case "bottom_middle": case "bottom_right": return 1f;
            default: return 0f;
        }
    }

    /** 按 layer 排序后的绘制顺序 */
    public static void collect(ModUiNode n, List<ModUiNode> out) {
        if (!n.visible) return;
        out.add(n);
        List<ModUiNode> kids = new ArrayList<>(n.children);
        kids.sort(Comparator.comparingInt(a -> a.layer));
        for (ModUiNode c : kids) collect(c, out);
    }
}
