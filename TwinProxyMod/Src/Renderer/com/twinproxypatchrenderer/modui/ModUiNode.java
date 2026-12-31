package com.twinproxypatchrenderer.modui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * EC ModUI 的一个节点。对齐 ModUIClient 的 ui/element/UIElement.java 字段。
 * uiJson 是扁平数组，每个对象带 parentNode，靠名字挂到父节点上。
 */
public final class ModUiNode {

    public String name = "";
    public String type = "panel";
    public String parentNode = "/";

    public final List<ModUiNode> children = new ArrayList<>();
    public ModUiNode parent;

    // 布局
    public String sizeX = "0";
    public String sizeY = "0";
    public String posX = "0";
    public String posY = "0";
    public String anchorFrom = "top-left";
    public String anchorTo = "top-left";

    // 外观
    public int color = 0;
    public boolean hasColor = false;
    public float alpha = 1f;
    public boolean visible = true;
    public int layer = 0;
    public boolean clip = false;

    // 文字
    public String text = "";
    public float fontSize = 1f;
    public boolean textShadow = true;
    public String textAlignment = "left";
    public String fontName = null;

    // 图片
    public String textureUrl = null;
    /** 服务端给的缓存键（SetTextureUrl 里分号前那段），磁盘缓存靠它命中，不能丢 */
    public String textureCacheKey = null;
    public String textureRef = null;
    public float uvX, uvY, uvW, uvH;
    /** SetSprite 给的贴图路径，和 textureUrl 分开存，谁后设用谁 */
    public String spritePath = null;
    /** SetSpriteColor 的乘法染色，默认白=不染色 */
    public float sprR = 1f, sprG = 1f, sprB = 1f;
    public boolean hasSpriteColor = false;
    /** 图片旋转：角度顺时针，轴心是元素内相对坐标（0~1 或像素） */
    public float rotAngle = 0f;
    public float rotPivotX = 0.5f, rotPivotY = 0.5f;

    // 尺寸约束
    public float maxW = -1f, maxH = -1f, minW = -1f, minH = -1f;

    // 裁剪
    public float clipOffX = 0f, clipOffY = 0f;

    // 按钮四态贴图与文字
    public String btnDefault = null, btnHover = null, btnPressed = null, btnLabel = null;
    /** 官方 clientClose：点这个按钮等于关界面 */
    public boolean clientClose = false;

    /** 官方 orientation：stack_panel 的排列方向 */
    public String orientation = null;
    /** 官方 linePadding：多行文字的额外行距（像素） */
    public float linePadding = 0f;
    /** 官方 textureTmpFile：服务端给的临时贴图文件名 */
    public String textureTmpFile = null;

    // 滚动视图
    public String scrollContentX = null, scrollContentY = null;
    public float scrollOffset = 0f;
    public int scrollPercent = 0;

    // 可拖拽元素的边界（自定义）
    public boolean dragCustomBoundary = false;
    public float dragMinX, dragMaxX, dragMinY, dragMaxY;
    public float dragPosX, dragPosY;
    public boolean hasDragPos = false;

    /** RenderEntity 的纸娃娃配置原文，等纸娃娃渲染接上再消费 */
    public String paperDoll = null;
    /** AddAnimations 的动画配置原文，等 AnimationManager 接上再消费 */
    public String animJson = null;

    // 精灵图动画（sequence）：一格里一帧，按 interval 秒轮播
    public boolean hasSequence = false;
    public float seqFrameW, seqFrameH;
    public float seqSheetW, seqSheetH;
    public float seqInterval = 0.1f;
    public boolean seqLoop = true;
    public long seqStartTime;

    // 场景内挂的九宫格（uiJson 直接给 insets，省掉 sidecar json）
    public boolean nineSlice = false;
    public int nsLeft, nsTop, nsRight, nsBottom;
    public int nsBaseW, nsBaseH;

    // 解算结果
    public float rx, ry, rw, rh;

    public int colorARGB() {
        if (!hasColor) return 0;
        // 显式下发 alpha=00 就是让元素隐身，不能拿节点 alpha 兜底改回不透明
        int a = (int) (((color >> 24) & 0xFF) * alpha);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }

    public boolean hasTexture() {
        return (textureUrl != null && !textureUrl.isEmpty())
                || (textureRef != null && !textureRef.isEmpty());
    }

    public static ModUiNode fromJson(JsonObject o) {
        ModUiNode n = new ModUiNode();
        n.name = str(o, "name", "");
        n.type = str(o, "type", "panel");
        n.parentNode = str(o, "parentNode", "/");

        JsonArray size = arr(o, "size");
        if (size != null && size.size() >= 2) {
            n.sizeX = strOf(size.get(0), "0");
            n.sizeY = strOf(size.get(1), "0");
        }
        JsonArray pos = arr(o, "position");
        if (pos != null && pos.size() >= 2) {
            n.posX = strOf(pos.get(0), "0");
            n.posY = strOf(pos.get(1), "0");
        }
        n.anchorFrom = str(o, "anchorFrom", "top-left");
        n.anchorTo = str(o, "anchorTo", "top-left");

        String c = str(o, "color", null);
        if (c != null) {
            n.color = parseColor(c);
            n.hasColor = true;
        }
        if (o.has("alpha")) n.alpha = f(o, "alpha", 1f);
        if (o.has("visible")) n.visible = b(o, "visible", true);
        if (o.has("layer")) n.layer = i(o, "layer", 0);
        if (o.has("clip")) n.clip = b(o, "clip", false);

        n.text = str(o, "text", "");
        if (o.has("fontSize")) n.fontSize = f(o, "fontSize", 1f);
        if (o.has("textShadow")) n.textShadow = b(o, "textShadow", true);
        n.textAlignment = str(o, "textAlignment", "left");
        if (o.has("font")) n.fontName = str(o, "font", null);

        if (o.has("textures")) {
            JsonElement t = o.get("textures");
            if (t.isJsonArray() && t.getAsJsonArray().size() > 0) {
                n.textureRef = strOf(t.getAsJsonArray().get(0), null);
            } else if (t.isJsonPrimitive()) {
                n.textureRef = t.getAsString();
            }
        }
        if (o.has("textureUrl")) {
            n.textureUrl = str(o, "textureUrl", null);
            // 官方口径：有 textureTmpFile 就用它当 key，否则从 url 末段提取
            n.textureCacheKey = ModUiTexture.deriveCacheKey(n.textureUrl, str(o, "textureTmpFile", null));
        }
        JsonArray uv = arr(o, "uv");
        if (uv != null && uv.size() >= 2) {
            n.uvX = (float) uv.get(0).getAsDouble();
            n.uvY = (float) uv.get(1).getAsDouble();
        }
        JsonArray uvs = arr(o, "uvSize");
        if (uvs != null && uvs.size() >= 2) {
            n.uvW = (float) uvs.get(0).getAsDouble();
            n.uvH = (float) uvs.get(1).getAsDouble();
        }

        // sequence 动画
        if (o.has("sequence") && o.get("sequence").isJsonObject()) {
            JsonObject sq = o.getAsJsonObject("sequence");
            JsonArray fs = arr(sq, "uvSize");
            JsonArray sl = arr(sq, "uvLength");
            if (fs != null && fs.size() >= 2 && sl != null && sl.size() >= 2) {
                n.seqFrameW = (float) fs.get(0).getAsDouble();
                n.seqFrameH = (float) fs.get(1).getAsDouble();
                n.seqSheetW = (float) sl.get(0).getAsDouble();
                n.seqSheetH = (float) sl.get(1).getAsDouble();
                if (sq.has("interval")) n.seqInterval = f(sq, "interval", 0.1f);
                if (n.seqInterval <= 0) n.seqInterval = 0.1f;
                if (sq.has("loop")) n.seqLoop = b(sq, "loop", true);
                n.hasSequence = true;
                n.seqStartTime = System.currentTimeMillis();
            }
        }

        // 九宫格 insets（字段名兼容几种写法）
        JsonArray ns = null;
        if (o.has("nineSlice") && o.get("nineSlice").isJsonArray()) ns = arr(o, "nineSlice");
        else if (o.has("nineSliceInsets") && o.get("nineSliceInsets").isJsonArray()) ns = arr(o, "nineSliceInsets");
        else if (o.has("insets") && o.get("insets").isJsonArray()) ns = arr(o, "insets");
        if (ns != null && ns.size() >= 4) {
            n.nsLeft = (int) ns.get(0).getAsDouble();
            n.nsTop = (int) ns.get(1).getAsDouble();
            n.nsRight = (int) ns.get(2).getAsDouble();
            n.nsBottom = (int) ns.get(3).getAsDouble();
            n.nineSlice = true;
        }

        // ---- 官方 UIElement 字段（真包只认这些名字）----
        JsonArray maxS = arr(o, "maxSize");
        if (maxS != null && maxS.size() >= 2) {
            n.maxW = (float) maxS.get(0).getAsDouble();
            n.maxH = (float) maxS.get(1).getAsDouble();
        }
        JsonArray minS = arr(o, "minSize");
        if (minS != null && minS.size() >= 2) {
            n.minW = (float) minS.get(0).getAsDouble();
            n.minH = (float) minS.get(1).getAsDouble();
        }
        JsonArray clipOff = arr(o, "clipOffset");
        if (clipOff != null && clipOff.size() >= 2) {
            n.clipOffX = (float) clipOff.get(0).getAsDouble();
            n.clipOffY = (float) clipOff.get(1).getAsDouble();
        }
        if (o.has("orientation")) n.orientation = str(o, "orientation", null);

        // UIElementText
        if (o.has("linePadding")) n.linePadding = f(o, "linePadding", 0f);
        else if (o.has("line_padding")) n.linePadding = f(o, "line_padding", 0f);

        // UIElementImage：官方叫 rotateAngle / rotatePivot
        if (o.has("rotateAngle")) n.rotAngle = f(o, "rotateAngle", 0f);
        else if (o.has("rotAngle")) n.rotAngle = f(o, "rotAngle", 0f);
        JsonArray pivot = arr(o, "rotatePivot");
        if (pivot != null && pivot.size() >= 2) {
            n.rotPivotX = (float) pivot.get(0).getAsDouble();
            n.rotPivotY = (float) pivot.get(1).getAsDouble();
        }
        if (o.has("textureTmpFile")) n.textureTmpFile = str(o, "textureTmpFile", null);
        // 顶层 uvLength（sequence 对象内也有同名，两处都收）
        JsonArray uvLen = arr(o, "uvLength");
        if (uvLen != null && uvLen.size() >= 2) {
            n.seqSheetW = (float) uvLen.get(0).getAsDouble();
            n.seqSheetH = (float) uvLen.get(1).getAsDouble();
        }
        if (o.has("interval")) n.seqInterval = f(o, "interval", n.seqInterval);
        if (o.has("loop")) n.seqLoop = b(o, "loop", n.seqLoop);

        // UIElementButton：官方三态字段就叫 default / hover / pressed
        if (o.has("default")) n.btnDefault = str(o, "default", null);
        if (o.has("hover")) n.btnHover = str(o, "hover", null);
        if (o.has("pressed")) n.btnPressed = str(o, "pressed", null);
        if (o.has("button_label")) n.btnLabel = str(o, "button_label", null);
        if (o.has("clientClose")) n.clientClose = b(o, "clientClose", false);

        // UIElementScroll
        JsonArray cs2 = arr(o, "contentSize");
        if (cs2 != null && cs2.size() >= 2) {
            n.scrollContentX = strOf(cs2.get(0), null);
            n.scrollContentY = strOf(cs2.get(1), null);
        }
        if (o.has("viewPos")) n.scrollOffset = f(o, "viewPos", n.scrollOffset);
        else if (o.has("viewPosPercent")) n.scrollPercent = i(o, "viewPosPercent", n.scrollPercent);

        // UIElementPaperDoll
        if (o.has("doll")) n.paperDoll = o.get("doll").toString();
        return n;
    }

    static int parseColor(String s) {
        try {
            String v = s.trim();
            if (v.startsWith("#")) v = v.substring(1);
            if (v.length() == 6) return 0xFF000000 | Integer.parseInt(v, 16);
            if (v.length() == 8) {
                long x = Long.parseLong(v, 16);
                return (int) x;
            }
            return (int) Long.parseLong(v);
        } catch (Throwable t) {
            return 0xFFFFFFFF;
        }
    }

    static String str(JsonObject o, String k, String def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        try {
            return o.get(k).getAsString();
        } catch (Throwable t) {
            return def;
        }
    }

    static String strOf(JsonElement e, String def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive()) {
            try {
                return e.getAsString();
            } catch (Throwable t) {
                return def;
            }
        }
        return def;
    }

    static JsonArray arr(JsonObject o, String k) {
        if (!o.has(k)) return null;
        JsonElement e = o.get(k);
        return e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    static float f(JsonObject o, String k, float def) {
        try {
            return o.get(k).getAsFloat();
        } catch (Throwable t) {
            return def;
        }
    }

    static int i(JsonObject o, String k, int def) {
        try {
            return o.get(k).getAsInt();
        } catch (Throwable t) {
            return def;
        }
    }

    static boolean b(JsonObject o, String k, boolean def) {
        try {
            return o.get(k).getAsBoolean();
        } catch (Throwable t) {
            return def;
        }
    }
}
