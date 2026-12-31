package com.twinproxypatch.hotreload;

import com.twinproxypatch.PatchConfig;
import com.twinproxypatch.PatchCore;
import com.twinproxypatch.PatchLog;
import com.twinproxypatch.policy.PacketFilterAction;
import com.twinproxypatch.policy.PacketFilterRule;
import com.twinproxypatch.policy.PacketFilterRuleSet;
import com.twinproxypatch.Translation;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

/* v1.0.8.6: 默认策略,转发现有全部决策逻辑（规则引擎/容错开关/踢人翻译/未知包去重）。 */
final class DefaultStrategy implements PatchStrategy {

    /** 未知包 ID 去重记录（原 Hook 逻辑迁移至此，避免同一 ID 反复刷日志） */
    private static final Set<Integer> UNKNOWN_IDS = ConcurrentHashMap.newKeySet();
    private static final int MAX_UNKNOWN_LOG = 32;

    public String name() {
        return "default";
    }

    public int filterPacket(int id, String typeName, String version) {
        PatchConfig c = PatchConfig.CURRENT;
        if (c == null) {
            return PatchStrategy.PASS;
        }
        // v1.1.0.3: 屏蔽网易魔改包,内置黑名单（set_border_size/lerp/leap、remove_mob_effect + id76）
        // v1.1.1.6: 内置黑名单尊重用户规则,控制面板把同名规则置 enabled=false 则放行
        // （此前"强制生效、不看用户规则"，导致控制面板 DROP 开关形同虚设）
        if (c.netease != null && c.netease.blockMagicPackets) {
            PacketFilterRuleSet userRules = PacketFilterRuleSet.safe(
                    c.policy != null ? c.policy.rules : null);
            for (PacketFilterRule r : PacketFilterRuleSet.defaults().getRules()) {
                PacketFilterRule userOverride = userRules.getRule(r.getName());
                if (userOverride != null && !userOverride.isEnabled()) {
                    continue; // 用户显式禁用该规则 → 内置黑名单放行
                }
                if (r.isEnabled() && r.versionOk(version) && r.matches(id, typeName)) {
                    return r.getAction() == PacketFilterAction.DROP ? PatchStrategy.DROP : PatchStrategy.PASS;
                }
            }
            // v1.1.0.4: 用户自定义包 ID 屏蔽（netease.blockPacketIds），总开关开启时一并生效
            if (c.netease.blockPacketIds != null && !c.netease.blockPacketIds.isEmpty()
                    && c.netease.blockPacketIds.contains(id)) {
                return PatchStrategy.DROP;
            }
        }
        if (c.policy == null || !c.policy.enabled) {
            return PatchStrategy.PASS;
        }
        PacketFilterAction act = PacketFilterRuleSet.safe(c.policy.rules)
                .findAction(id, typeName, version);
        return act == PacketFilterAction.DROP ? PatchStrategy.DROP : PatchStrategy.PASS;
    }

    public boolean shouldTranslateKick() {
        return PatchCore.shouldTranslateKick();
    }

    public String translateKick(String raw) {
        return Translation.translateKick(raw);
    }

    public boolean shouldSkipRegistry() {
        return PatchCore.skipRegistryEnabled();
    }

    public boolean shouldSkipTags() {
        return PatchCore.skipTagsEnabled();
    }

    public boolean logUnknownId(int id, int entries) {
        if (UNKNOWN_IDS.size() >= MAX_UNKNOWN_LOG) {
            return false;
        }
        return UNKNOWN_IDS.add(id);
    }
}

