package com.twinproxypatchrenderer.modui.ec;

/**
 * 纸娃娃（3D 人物预览）。官方用 DrawContext.addEntity + EntityRenderDispatcher 把实体塞进 GUI 层，
 * 这一步和我们 Renderer 的实体渲染管线冲突，先保留节点结构与布局参与，绘制留空，
 * 后面单独接（要先把 entity_mapping 的 Bedrock rid -> Java eid 跑通才有实体可画）。
 */
public class UIElementPaperDoll extends UIElement {

    private com.google.gson.JsonObject dollJson;

    public UIElementPaperDoll(String name, String type) {
        super(name, type);
    }


    /** RenderEntity 指令会调到这里，先接住数据，等实体映射跑通再真正渲染 */
    public void setDollFromJson(com.google.gson.JsonObject obj) {
        this.dollJson = obj;
    }

    public com.google.gson.JsonObject getDollJson() {
        return dollJson;
    }

    @Override
    public void render(EcContext context, float tickDelta) {
        // TODO: 接 EntityRenderDispatcher 后补
    }
}
