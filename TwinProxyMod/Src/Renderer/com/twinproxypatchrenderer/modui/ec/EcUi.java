package com.twinproxypatchrenderer.modui.ec;

/**
 * 官方 UIManager 的最小替身：官方的 UIManager 把网络、屏、HUD 全揉在一起，
 * 我们这边网络在 ModUiBridge、HUD 在 ModUiHud，所以这里只留引擎真正需要的那部分 ——
 * 持有 HUD/Stack 两棵树，以及 CloseStackUI 的回调。
 */
public final class EcUi {

    private static final EcUi INSTANCE = new EcUi();

    public static EcUi getInstance() {
        return INSTANCE;
    }

    private EcUi() {}

    public UITree hudTree;
    public UITree stackTree;

    private volatile boolean stackCloseRequested;
    private volatile Runnable onStackClose;

    public void setOnStackClose(Runnable r) {
        this.onStackClose = r;
    }

    public void handleStackClose() {
        stackCloseRequested = true;
        Runnable r = onStackClose;
        if (r != null) {
            try {
                r.run();
            } catch (Throwable t) {
                EcCtx.LOGGER.warn("[ModUI] onStackClose 回调抛异常", t);
            }
        }
    }

    public boolean consumeStackClose() {
        boolean v = stackCloseRequested;
        stackCloseRequested = false;
        return v;
    }
}
