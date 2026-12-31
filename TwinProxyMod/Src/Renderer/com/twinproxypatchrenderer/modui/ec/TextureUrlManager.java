package com.twinproxypatchrenderer.modui.ec;

import com.twinproxypatchrenderer.modui.ModUiTexture;
import net.minecraft.class_2960;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 官方 TextureUrlManager 自己开线程下载 PNG、用 NativeImage 上传纹理。
 * 我们这里不重复造：下载、落盘缓存、上传 GPU 全交给已有的 ModUiTexture
 * （缓存目录 twinproxy/moduicache），本类只做一层"请求 -> 回调"的适配。
 *
 * 语义对齐官方：requestTexture 命中立即回调，未命中挂起，由 tick() 每帧重试。
 */
public final class TextureUrlManager {

    private static final TextureUrlManager INSTANCE = new TextureUrlManager();

    public static TextureUrlManager getInstance() {
        return INSTANCE;
    }

    private TextureUrlManager() {}

    /** key -> {url, cacheKey, callback} */
    private final Map<String, Object[]> pending = new LinkedHashMap<>();

    public void requestTexture(String url, String cacheKey, Consumer<class_2960> callback) {
        if (url == null || url.isEmpty() || callback == null) return;
        String key = (cacheKey == null || cacheKey.isEmpty()) ? extractCacheKey(url) : cacheKey;
        if (key == null) key = "u" + Integer.toHexString(url.hashCode());

        class_2960 id = ModUiTexture.get(url, key);
        if (id != null) {
            callback.accept(id);
            return;
        }
        pending.putIfAbsent(url + "|" + key, new Object[]{url, key, callback});
    }

    @SuppressWarnings("unchecked")
    public void tick() {
        ModUiTexture.tick();
        if (pending.isEmpty()) return;
        Iterator<Map.Entry<String, Object[]>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Object[] e = it.next().getValue();
            class_2960 id = ModUiTexture.get((String) e[0], (String) e[1]);
            if (id != null) {
                try {
                    ((Consumer<class_2960>) e[2]).accept(id);
                } catch (Throwable t) {
                    EcCtx.LOGGER.warn("[ModUI] 纹理回调异常", t);
                }
                it.remove();
            }
        }
    }

    public static String extractCacheKey(String url) {
        return ModUiTexture.deriveCacheKey(url, null);
    }

    public void cleanup() {
        pending.clear();
        ModUiTexture.cleanup();
    }

    public int pendingCount() {
        return pending.size();
    }
}
