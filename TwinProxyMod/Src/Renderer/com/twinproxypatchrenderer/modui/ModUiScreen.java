package com.twinproxypatchrenderer.modui;

import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_11909;
import net.minecraft.class_332;
import net.minecraft.class_437;

/**
 * ModUI 交互界面：把 EC 下发的 UI 树铺在屏幕上，接鼠标点击回包。
 * 官方是把自己的 Screen 塞进 HUD 栈，这里等价，只是由 F10 手动开。
 */
public class ModUiScreen extends class_437 {

    public ModUiScreen() {
        super(net.minecraft.class_2561.method_43470("ModUI"));
    }

    @Override
    public boolean method_25402(class_11909 ev, boolean doubled) {
        double mx = ev.comp_4798();
        double my = ev.comp_4799();
        int btn = ev.comp_4800().comp_4801();
        if (ModUiHud.get().mouseClicked(mx, my, btn)) {
            return true;
        }
        return super.method_25402(ev, doubled);
    }

    @Override
    public void method_25394(class_332 ctx, int mouseX, int mouseY, float delta) {
        boolean wasScreen = ModUiHud.drawingAsScreen;
        ModUiHud.drawingAsScreen = true;
        ModUiHud.get().draw(ctx);
        ModUiHud.drawingAsScreen = wasScreen;
    }

    @Override
    public void method_25426() {
        RLog.info("ModUI 界面打开 " + ModUiHud.get().stat());
    }

    @Override
    public void method_25419() {
        RLog.info("ModUI 界面关闭 " + ModUiClick.stat());
        super.method_25419();
    }

}
