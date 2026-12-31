package com.twinproxypatchrenderer.modui;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.twinproxypatchrenderer.RLog;
import com.twinproxypatchrenderer.modui.ec.EcContext;
import com.twinproxypatchrenderer.modui.ec.EcUi;
import com.twinproxypatchrenderer.modui.ec.TextureUrlManager;
import com.twinproxypatchrenderer.modui.ec.UICommandProcessor;
import com.twinproxypatchrenderer.modui.ec.UIElement;
import com.twinproxypatchrenderer.modui.ec.UITree;
import net.minecraft.class_332;

import java.util.List;

/**
 * ModUI 的 HUD 层与弹窗层状态。
 *
 * 渲染引擎已经换成官方 EaseCation ModUIClient 的元素树（原样移植在 modui.ec 包里），
 * 本类退化成三个职责：事件分流、屏幕尺寸跟随、点击分派。
 *
 * HUD 树：常驻叠加层，ResponseHudNodeDataEvent 初始化一次
 * Stack 树：模态界面，RequestCreateStackNodeEvent 开、RequestRemoveStackNodeEvent 关
 */
public final class ModUiHud {

    private static final ModUiHud INST = new ModUiHud();

    public static ModUiHud get() {
        return INST;
    }

    private ModUiHud() {}

    private final Gson gson = new Gson();

    private UITree hudTree;
    private UITree stackTree;

    public volatile boolean hudOn = false;
    public volatile boolean stackOn = false;

    private volatile int lastW = -1;
    private volatile int lastH = -1;

    private float tickDelta;

    public void onEvent(ModUiCodec.Event ev) {
        if (ev == null || ev.name == null) return;

        int w = lastW > 0 ? lastW : 640;
        int h = lastH > 0 ? lastH : 360;

        switch (ev.name) {
            case ModUiCodec.EV_HUD_INIT: {
                if (ev.uiJson == null) return;
                UITree t = new UITree(w, h);
                try {
                    t.initFromJson(ev.uiJson);
                } catch (Throwable ex) {
                    RLog.info("ModUI HUD 解析失败 " + ex);
                    return;
                }
                hudTree = t;
                hudOn = !t.getRoot().getChildren().isEmpty();
                EcUi.getInstance().hudTree = t;
                lastW = -1;
                RLog.info("ModUI HUD 初始化，节点 " + count(t));
                break;
            }
            case ModUiCodec.EV_STACK_CREATE: {
                if (ev.uiJson == null) return;
                UITree t = new UITree(w, h);
                try {
                    t.initFromJson(ev.uiJson);
                } catch (Throwable ex) {
                    RLog.info("ModUI 弹窗解析失败 " + ex);
                    return;
                }
                stackTree = t;
                stackOn = !t.getRoot().getChildren().isEmpty();
                EcUi.getInstance().stackTree = t;
                lastW = -1;
                RLog.info("ModUI 弹窗打开，节点 " + count(t));
                break;
            }
            case ModUiCodec.EV_CONTROL: {
                applyCommands(ev);
                break;
            }
            case ModUiCodec.EV_STACK_CLOSE: {
                stackOn = false;
                stackTree = null;
                EcUi.getInstance().stackTree = null;
                RLog.info("ModUI 弹窗关闭");
                break;
            }
            default:
                break;
        }
    }

    private void applyCommands(ModUiCodec.Event ev) {
        UITree target = pickTree(ev.uiName);
        if (target == null) {
            RLog.info("ModUI 指令落空：没有可用的树 uiName=" + ev.uiName);
            return;
        }
        JsonArray arr = toJsonArray(ev.commandList);
        if (arr == null || arr.size() == 0) return;
        try {
            boolean ok = UICommandProcessor.processBatch(target, arr);
            lastW = -1;
            RLog.info("ModUI 指令 " + arr.size() + " 条" + (ok ? " 全部生效" : " 有失败"));
        } catch (Throwable t) {
            RLog.info("ModUI 指令异常 " + t);
        }
    }

    /** uiName 只会是 nukkitHudUI / nukkitStackUI，按名字挑树；没名字就打当前模态 */
    private UITree pickTree(String uiName) {
        if (uiName != null) {
            String n = uiName.toLowerCase();
            if (n.contains("hud")) return hudOn ? hudTree : null;
            if (n.contains("stack")) return stackOn ? stackTree : null;
        }
        if (stackOn && stackTree != null) return stackTree;
        return hudOn ? hudTree : null;
    }

    private JsonArray toJsonArray(List<?> list) {
        if (list == null || list.isEmpty()) return null;
        try {
            return gson.toJsonTree(list).getAsJsonArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static int count(UITree t) {
        int[] n = {0};
        walk(t.getRoot(), n);
        return n[0];
    }

    private static void walk(UIElement e, int[] n) {
        for (UIElement c : e.getChildren()) {
            n[0]++;
            walk(c, n);
        }
    }

    public void draw(class_332 ctx) {
        if (ctx == null) return;

        int w = ctx.method_51421();
        int h = ctx.method_51443();
        ensureLayout(w, h);

        // 下载中的贴图每帧推进一次（成功即上传 GPU）
        TextureUrlManager.getInstance().tick();

        EcContext ec = new EcContext(ctx);
        if (hudOn && hudTree != null) {
            hudTree.tickAnimations();
            hudTree.getRoot().renderTree(ec, tickDelta);
        }
        if (stackOn && stackTree != null) {
            stackTree.tickAnimations();
            stackTree.getRoot().renderTree(ec, tickDelta);
        }
    }

    private void ensureLayout(int w, int h) {
        if (w == lastW && h == lastH) return;
        lastW = w;
        lastH = h;
        if (hudTree != null) hudTree.updateLayout(w, h);
        if (stackTree != null) stackTree.updateLayout(w, h);
    }

    public boolean active() {
        return hudOn || stackOn;
    }

    /** 有没有可展示的节点（防止空树也开界面） */
    public boolean hasAny() {
        if (stackOn && stackTree != null && !stackTree.getRoot().getChildren().isEmpty()) return true;
        return hudOn && hudTree != null && !hudTree.getRoot().getChildren().isEmpty();
    }

    /** 由 ModUiScreen 置位：在独立界面里画，坐标用屏幕原点 */
    public static volatile boolean drawingAsScreen;

    /**
     * 鼠标点击。返回 true 表示这一下被 UI 吃掉了。
     * 顺序：弹窗（模态）优先，其次 HUD；同一棵树里后画的（子节点、后加节点）优先。
     */
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return false;

        UITree t = (stackOn && stackTree != null) ? stackTree : (hudOn ? hudTree : null);
        if (t == null) return false;

        UIElement hit = hitTest(t.getRoot(), (float) mx, (float) my);
        if (hit == null) return false;

        // 点到的是图标/文字这种子元素时，往上找最近的可点祖先
        UIElement eff = nearestClickable(hit);
        String name = eff.getName() == null ? "" : eff.getName();
        String path = eff.getFullPath() != null ? eff.getFullPath() : pathOf(eff);

        boolean isStack = (t == stackTree);
        ModUiClick.onButton(isStack ? "nukkitStackUI" : "nukkitHudUI", path, name, isStack);

        // clientClose：点了直接关栈屏
        if (isStack && isClientClose(eff)) {
            stackOn = false;
            stackTree = null;
            EcUi.getInstance().stackTree = null;
        }
        return true;
    }

    private static UIElement hitTest(UIElement root, float x, float y) {
        List<UIElement> kids = root.getChildren();
        for (int i = kids.size() - 1; i >= 0; i--) {
            UIElement c = kids.get(i);
            if (!c.isVisible() || c.getAlpha() <= 0) continue;
            UIElement r = hitTest(c, x, y);
            if (r != null) return r;
        }
        return root.containsPoint(x, y) ? root : null;
    }

    private static UIElement nearestClickable(UIElement start) {
        UIElement p = start;
        while (p != null && p.getParent() != null) {
            if (isClickable(p)) return p;
            p = p.getParent();
        }
        return start;
    }

    private static boolean isClickable(UIElement e) {
        String tp = e.getType() == null ? "" : e.getType().toLowerCase();
        return tp.contains("button") || tp.contains("btn");
    }

    private static boolean isClientClose(UIElement e) {
        try {
            if (e instanceof com.twinproxypatchrenderer.modui.ec.UIElementButton) {
                return ((com.twinproxypatchrenderer.modui.ec.UIElementButton) e).isClientClose();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String pathOf(UIElement e) {
        StringBuilder sb = new StringBuilder();
        java.util.ArrayDeque<String> parts = new java.util.ArrayDeque<>();
        UIElement p = e;
        while (p != null && p.getParent() != null) {
            if (p.getName() != null && !p.getName().isEmpty()) parts.addFirst(p.getName());
            p = p.getParent();
        }
        for (String s : parts) sb.append('/').append(s);
        return sb.length() == 0 ? "/" : sb.toString();
    }

    public String stat() {
        return "hud=" + hudOn + (hudTree != null ? "(" + count(hudTree) + ")" : "")
                + " stack=" + stackOn + (stackTree != null ? "(" + count(stackTree) + ")" : "")
                + " " + ModUiBridge.stat();
    }
}
