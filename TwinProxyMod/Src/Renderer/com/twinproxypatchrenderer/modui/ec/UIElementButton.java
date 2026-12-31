package com.twinproxypatchrenderer.modui.ec;

import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_327;
import net.minecraft.class_3298;
import net.minecraft.class_332;
import net.minecraft.class_5912;

import com.google.gson.JsonObject;

/**
 * Button element with three-state textures (default, hover, pressed) and label.
 * For "buttonSlice" type, textures are rendered with nine-slice stretching.
 */
public class UIElementButton extends UIElement {

    private String defaultTexture;
    private String hoverTexture;
    private String pressedTexture;
    private String buttonLabel = "";
    private class_2960 defaultTextureId;
    private class_2960 hoverTextureId;
    private class_2960 pressedTextureId;

    // Nine-slice info per texture state (lazily loaded)
    private NineSliceInfo defaultNs, hoverNs, pressedNs;
    private boolean nsLoaded = false;

    // Interaction state
    private boolean hovered = false;
    private boolean pressed = false;

    // When true, clicking this button closes the StackUI (same as pressing ESC)
    private boolean clientClose = false;

    public UIElementButton(String name, String type) {
        super(name, type);
    }

    @Override
    public void initFromJson(JsonObject json) {
        super.initFromJson(json);

        if (json.has("default")) {
            defaultTexture = json.get("default").getAsString();
            defaultTextureId = resolveTexture(defaultTexture);
        }
        if (json.has("hover")) {
            hoverTexture = json.get("hover").getAsString();
            hoverTextureId = resolveTexture(hoverTexture);
        }
        if (json.has("pressed")) {
            pressedTexture = json.get("pressed").getAsString();
            pressedTextureId = resolveTexture(pressedTexture);
        }
        if (json.has("button_label")) {
            buttonLabel = json.get("button_label").getAsString();
        }
        if (json.has("clientClose")) {
            clientClose = json.get("clientClose").getAsBoolean();
        }
    }

    private void ensureNsLoaded() {
        if (!nsLoaded) {
            defaultNs = NineSliceInfo.forTexture(defaultTexture);
            hoverNs = NineSliceInfo.forTexture(hoverTexture);
            pressedNs = NineSliceInfo.forTexture(pressedTexture);
            nsLoaded = true;
        }
    }

    @Override
    public void render(EcContext context, float tickDelta) {
        if (!isVisible() || getAlpha() <= 0) return;

        int x = (int) getResolvedX();
        int y = (int) getResolvedY();
        int w = (int) getResolvedWidth();
        int h = (int) getResolvedHeight();

        if (w <= 0 || h <= 0) return;

        // Determine which texture and nine-slice info to show
        class_2960 activeTexture;
        NineSliceInfo activeNs;
        ensureNsLoaded();

        if (pressed && pressedTextureId != null) {
            activeTexture = pressedTextureId;
            activeNs = pressedNs;
        } else if (hovered && hoverTextureId != null) {
            activeTexture = hoverTextureId;
            activeNs = hoverNs;
        } else {
            activeTexture = defaultTextureId;
            activeNs = defaultNs;
        }

        // Render button background
        if (activeTexture != null) {
            int alpha = (int) (getAlpha() * 255);
            int color = (alpha << 24) | 0xFFFFFF;

            if (activeNs != null && activeNs.isNineSlice() && activeNs.baseWidth > 0 && activeNs.baseHeight > 0) {
                UIElementImage.renderNineSliceStatic(context, activeTexture, x, y, w, h, activeNs, color);
            } else {
                context.drawTexture(EcContext.GUI, activeTexture, x, y, 0, 0, w, h, w, h, color);
            }
        }

        // Render button label
        if (buttonLabel != null && !buttonLabel.isEmpty()) {
            class_327 textRenderer = class_310.method_1551().field_1772;
            int textWidth = textRenderer.method_1727(buttonLabel);
            int textX = x + (w - textWidth) / 2;
            int textY = y + (h - textRenderer.field_2000) / 2;
            int alpha = (int) (getAlpha() * 255);
            int color = (alpha << 24) | 0xFFFFFF;
            context.drawText(textRenderer, buttonLabel, textX, textY, color, true);
        }
    }

    public void updateHoverState(double mouseX, double mouseY) {
        hovered = containsPoint((float) mouseX, (float) mouseY);
    }

    private static class_2960 resolveTexture(String bedrockPath) {
        if (bedrockPath == null || bedrockPath.isEmpty()) return null;
        String path = bedrockPath.toLowerCase(java.util.Locale.ROOT);
        // Strip .jpg/.jpeg extension (ViaBedrock converts them to .png)
        if (path.endsWith(".jpg")) {
            path = path.substring(0, path.length() - 4) + ".png";
        } else if (path.endsWith(".jpeg")) {
            path = path.substring(0, path.length() - 5) + ".png";
        } else if (!path.endsWith(".png")) {
            path = path + ".png";
        }
        return class_2960.method_60654("minecraft:" + path);
    }

    // --- Setters for commands ---

    public void setDefaultTexture(String path) {
        this.defaultTexture = path;
        this.defaultTextureId = resolveTexture(path);
        this.nsLoaded = false;
    }

    public void setHoverTexture(String path) {
        this.hoverTexture = path;
        this.hoverTextureId = resolveTexture(path);
        this.nsLoaded = false;
    }

    public void setPressedTexture(String path) {
        this.pressedTexture = path;
        this.pressedTextureId = resolveTexture(path);
        this.nsLoaded = false;
    }

    public void setButtonLabel(String label) { this.buttonLabel = label; }
    public String getButtonLabel() { return buttonLabel; }

    public boolean isHovered() { return hovered; }
    public boolean isPressed() { return pressed; }
    public void setPressed(boolean pressed) { this.pressed = pressed; }
    public boolean isClientClose() { return clientClose; }
}
