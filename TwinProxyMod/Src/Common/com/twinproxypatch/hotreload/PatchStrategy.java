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

// ==================== PatchStrategy.java ====================
/* v1.0.8.6: 运行中热重载策略接口（Vape Value 体系借鉴,决策外置、运行中可换实现）。 */
public interface PatchStrategy {

    /** filterPacket 返回值：透传 */
    int PASS = 0;
    /** filterPacket 返回值：吞包（丢弃，不进解码） */
    int DROP = 1;

    /** 策略名称/版本描述（日志与 Web 面板展示用） */
    String name();

    /* 包过滤决策。默认实现转发到内置规则引擎（统一 TwinProxy.json policy.rules）。 */
    int filterPacket(int id, String typeName, String version);

    /** 是否启用断线原因翻译 */
    boolean shouldTranslateKick();

    /** 断线原因翻译；无译文返回 null */
    String translateKick(String raw);

    /** 是否启用注册表包容错（skipRegistry） */
    boolean shouldSkipRegistry();

    /** 是否启用标签包容错（skipTags） */
    boolean shouldSkipTags();

    /* 未知包 ID 是否记录（打印警告）。 */
    boolean logUnknownId(int id, int entries);
}

