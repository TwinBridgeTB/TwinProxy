package com.twinproxypatch.hotreload;

/**
 * 策略插件示例（v1.0.8.6 热重载）。
 *
 * 编译: 见 build-strategy.ps1 —— 产物 strategy-<ver>.jar 放入 B 端
 *       config\hotload\ 目录，Agent 后台守护每 2 秒检测：新版本号自动加载，
 *       或写 reload.flag 文件强制重载（无需重启游戏）。
 *
 * 要点:
 *  - 本类固定入口名 StrategyImpl（StrategyLoader 按此名字反射实例化）；
 *  - 想保留内置规则引擎（统一 TwinProxy.json）的兜底行为，就 new DefaultStrategy()
 *    作为 fallback（DefaultStrategy 已被 keep，插件 jar 可直接引用）；
 *  - 只依赖 JDK + PatchStrategy 接口，不依赖任何 MC 类；
 *  - 改完逻辑把版本号(文件名里的 ver)调高，再编译放进去即可。
 */
public class StrategyImpl implements PatchStrategy {

    /** 内置默认策略——保留规则引擎/容错/翻译/未知包去重的原有行为 */
    private final PatchStrategy fallback = new DefaultStrategy();

    public String name() {
        return "example-1.0";
    }

    public int filterPacket(int id, String typeName, String version) {
        // 示例：额外吞掉 id=97（网易魔改包）；其余走内置规则引擎
        if (id == 97) {
            return DROP;
        }
        return fallback.filterPacket(id, typeName, version);
    }

    public boolean shouldTranslateKick() {
        return fallback.shouldTranslateKick();
    }

    public String translateKick(String raw) {
        // 示例：自定义翻译，未命中走内置
        if (raw != null && raw.contains("outdated server")) {
            return "服务器版本过旧，请更新客户端";
        }
        return fallback.translateKick(raw);
    }

    public boolean shouldSkipRegistry() {
        return fallback.shouldSkipRegistry();
    }

    public boolean shouldSkipTags() {
        return fallback.shouldSkipTags();
    }

    public boolean logUnknownId(int id, int entries) {
        // 示例：全量打印未知包（不去重、无上限）——排查魔改包格式时用
        return true;
    }
}
