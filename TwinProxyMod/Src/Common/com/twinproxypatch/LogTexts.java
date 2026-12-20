package com.twinproxypatch;

/* 日志中英对照表。 */
public final class LogTexts {

    private LogTexts() {
    }

    /** 带变量的整句模板：中文模板 → 英文模板，{} 为变量占位 */
    private static final String[][] TPL = {
            // 注意：英文模板的 {} 顺序必须与中文模板的 {} 顺序严格一致
            { "【重连】{} 秒后自动重连 {} ({})，剩余尝试次数 {}", "[reconnect] {}s until auto reconnect to {} ({}), attempts left {}" },
            { "【重连】已发起连接: {} ({}) 累计重连={}", "[reconnect] connecting to: {} ({}) total reconnects={}" },
            { "【断线】标题={} | 原因={} | 中文翻译={}", "[disconnect] title={} | reason={} | translated={}" },
            { "【断线定位】退出前最近收到的 {} 个包:", "[disconnect-diag] last {} packets before exit:" },
            { "【容错汇总】注册表: 成功 {} / 跳过 {} | 标签: 成功 {} / 跳过 {}", "[tolerance-summary] registries: ok {} / skipped {} | tags: ok {} / skipped {}" },
            { "【容错】跳过{}数据 #{}", "[tolerance] skipped {} data #{}" },
            { "容错: 注册表={} | 标签={} | 踢人翻译={}", "tolerance: registries={} | tags={} | kick-translate={}" },
            { "【Via】目标协议已是 {}，无需设置", "[Via] target protocol already {}, nothing to do" },
            { "【Via】找不到协议版本 {}，跳过设置", "[Via] protocol version {} not found, skipping" },
            { "【Via】目标协议已设为 {}（原 {}）", "[Via] target protocol set to {} (was {})" },
            { "【GUI】控制面板已打开（v{}）", "[GUI] panel opened (v{})" },
            { "【GUI】配置已保存（reconnect={}）", "[GUI] config saved (reconnect={})" },
            { "【入口】TwinProxyPatch v{} 初始化（Fabric Mod）", "[entry] TwinProxyPatch v{} init (Fabric mod)" },
            { "TwinProxyPatch Agent v{} (JavaAgent) 启动", "TwinProxyPatch Agent v{} (JavaAgent) started" },
            { "未知包 ID={} (entries={}) 已被跳过,如为网易魔改包，请对照包格式表", "unknown packet ID={} (entries={}) skipped -- if it is a NetEase custom packet, check the packet format table" },
            { "blockreg: 已注册 {} 个自定义方块（失败 {}），已映射 {} 个状态 id", "blockreg: registered {} custom blocks ({} failed), {} state ids mapped" },
            { "blockreg: 未找到 {}，自定义方块不注册（继续泥土占位）", "blockreg: not found {}, custom blocks not registered (keeping dirt placeholder)" },
            { "blockreg: 注册 {} 失败: {}", "blockreg: register {} failed: {}" },
            { "blockstate: 方块状态表 size={} 泥土占位={}", "blockstate: blockstate table size={} dirt placeholder={}" },
            { "blockstate: 自定义方块 id {} → 泥土，累计替换 {}", "blockstate: custom block id {} -> dirt, total replaced {}" },
            { "blockpkt: 增量方块更新包 {} 个（{}）", "blockpkt: incremental block updates {} ({})" },
            { "[probe] 方块状态表命中 id {}（将替换）", "[probe] blockstate table hit id {} (will replace)" },
            { "[blockreg] 自定义方块 id {} → 已注册方块", "[blockreg] custom block id {} -> registered block" },
            { "chunkremap: 残留窗口内 id {} 个 sample=[{}]", "chunkremap: residual in-window ids {}, sample=[{}]" },
            { "chunkremap: [chunk @ {},{}] 改={} 残留={}", "chunkremap: [chunk @ {},{}] changed={} residual={}" },
            { "chunkremap: chunk={} 已改=", "chunkremap: chunks={} changed=" },
            { "idrw: 上行未匹配 id={}，原样透传", "idrw: upstream unmatched id={}, passed through" },
    };

    /** 碎片替换：清理英文行里残留的中文短语（兜底，不追求语法完美） */
    private static final String[][] SEGM = {
            { " 已改=", " changed=" },
            { " 放弃=", " rejected=" },
            { " 结构[有长度字段]=", " layout[len]=" },
            { " 结构[无长度字段]=", " layout[no-len]=" },
            { " id替换=", " ids-replaced=" },
            { " 残留=", " residual=" },
            { " 占位=", " placeholder=" },
            { " 泥土占位=", " dirt-placeholder=" },
            { " 个 sample=[", " samples sample=[" },
            { " 个（", " (" },
            { " 个状态 id", " state ids" },
            { " 个自定义方块（失败 ", " custom blocks (" },
            { "），已映射 ", "), mapped " },
            { "，原样透传", ", passed through" },
            { "，无需设置", ", nothing to do" },
            { "，跳过设置", ", skipping" },
            { "，自定义方块不注册（继续泥土占位）", ", custom blocks not registered (keeping dirt placeholder)" },
            { "（原 ", " (was " },
            { "（将替换）", " (will replace)" },
            { "→ 已注册方块", "-> registered block" },
            { "→ 泥土，累计替换 ", "-> dirt, total replaced " },
            { " 秒后自动重连 ", " s reconnecting to " },
            { "，剩余尝试次数 ", ", attempts left " },
            { " 初始化（Fabric Mod）", " init (Fabric mod)" },
            { " | 中文翻译=", " | translated=" },
            { " | 异常分布=", " | error histogram=" },
            { " | 异常=", " | error=" },
            { " 未找到(回退原逻辑)", " not-found (fallback to legacy)" },
            { "，跳过自动重连", ", auto reconnect skipped" },
            { " 个包:", " packets:" },
            { "注册表", "registry" },
            { "标签", "tag" },
            { "=开", "=on" },
            { "=关", "=off" },
    };

    private static final String[][] PAIRS = {
            // ===== 入口 / 配置 =====
            { "【入口】自定义方块注册结果: 已注册 ", "[entry] custom block registration: registered " },
            { "【入口】自定义方块注册异常: ", "[entry] custom block registration threw: " },
            { "【入口】初始化失败: ", "[entry] init failed: " },
            { "【入口】配置: ", "[entry] config: " },
            { "【配置】TwinProxy.json 热重载完成", "[config] TwinProxy.json hot reload done" },
            { "【配置】迁移旧主配置失败: ", "[config] migrating legacy main config failed: " },
            { "【配置】已迁移旧配置: ", "[config] legacy config migrated: " },
            { "【配置】保存失败: ", "[config] save failed: " },
            { "配置热重载异常: ", "config hot reload threw: " },
            { "日志路径: ", "log path: " },
            { "【加固】完整性校验失败，拒绝初始化", "[hardening] integrity check failed, init aborted" },

            // ===== 容错 / 注册表 =====
            { "【容错汇总】被跳过注册表（B 端缺失这些数据域）: ", "[tolerance-summary] skipped registries (missing on B side): " },
            { "【容错汇总】注册表: 成功 ", "[tolerance-summary] registries: ok " },
            { "【容错】跳过", "[tolerance] skipped" },
            { "容错: 注册表=", "tolerance: registries=" },
            { "[reg-mixin] handleRegistryData 顶层异常: ", "[reg-mixin] handleRegistryData top-level exception: " },
            { "[reg-mixin] 单人判定异常（按多人处理）: ", "[reg-mixin] singleplayer check threw (treat as multiplayer): " },
            { "[reg-mixin] 容错开关异常（按开处理）: ", "[reg-mixin] tolerance toggle threw (treat as on): " },
            { "[reg-mixin] handleRegistryData enter key=", "[reg-mixin] handleRegistryData enter key=" },

            // ===== 方块表 / 注册 / 重映射 =====
            { "blockreg: 初始化失败，保持泥土占位: ", "blockreg: init failed, keeping dirt placeholder: " },
            { "blockreg: 自定义方块 id ", "blockreg: custom block id " },
            { "blockreg: 已注册 ", "blockreg: registered " },
            { "blockreg: 未找到 ", "blockreg: not found " },
            { "blockreg: 注册 ", "blockreg: register " },
            { "blockstate: 反射初始化失败，占位不生效: ", "blockstate: reflection init failed, placeholder inactive: " },
            { "blockstate: 方块状态表 size=", "blockstate: blockstate table size=" },
            { "blockstate: 自定义方块 id ", "blockstate: custom block id " },
            { "[probe] 方块状态表命中 id ", "[probe] blockstate table hit id " },
            { "[idmap] id ", "[idmap] id " },
            { "blockpkt: 增量方块更新包 ", "blockpkt: incremental block update " },
            { "blockremap: 解析异常，原样透传: ", "blockremap: parse threw, passing through: " },
            { "blockremap: 入口异常，原样透传: ", "blockremap: entry threw, passing through: " },
            { "chunkremap: 改后回扫结构断裂（落笔破坏了结构）", "chunkremap: post-write rescan broke structure (write corrupted it)" },
            { "chunkremap: 改后回扫异常（落笔可能破坏结构）: ", "chunkremap: post-write rescan threw (write may have corrupted): " },
            { "chunkremap: 解析 dirt id 失败，退回 stone(1): ", "chunkremap: resolving dirt id failed, falling back to stone(1): " },
            { "chunkremap: 残留窗口内 id ", "chunkremap: residual in-window id " },
            { "chunkremap: chunk 原样透传 len=", "chunkremap: chunk passed through len=" },
            { "chunkremap: 入口异常，原样透传: ", "chunkremap: entry threw, passing through: " },
            { "chunkremap: dump 失败: ", "chunkremap: dump failed: " },
            { "chunkremap: dump ", "chunkremap: dump " },
            { "chunkremap: chunk=", "chunkremap: chunk=" },
            { "chunkremap: [chunk @ ", "chunkremap: [chunk @ " },

            // ===== 下行 / 上行改写 =====
            { "idrw: 上行未匹配 id=", "idrw: upstream unmatched id=" },
            { "idrw: 上行 REWRITE ", "idrw: upstream REWRITE " },
            { "idrw: REWRITE(A->B) ", "idrw: REWRITE(A->B) " },
            { "policy: 解码失败按规则吞包 id=", "policy: swallowing decode-failed packet per rule id=" },
            { "未知包 ID=", "unknown packet ID=" },

            // ===== 断线 / 重连 =====
            { "【断线定位】解码失败包 id=", "[disconnect-diag] decode-failed packet id=" },
            { "【断线定位】退出前未收到任何包", "[disconnect-diag] no packet received before exit" },
            { "【断线定位】退出前最近收到的 ", "[disconnect-diag] last received before exit: " },
            { "【断线定位】最近解码失败包: id=", "[disconnect-diag] last decode-failed packet: id=" },
            { "【断线】标题=", "[disconnect] title=" },
            { "【重连】断线界面引用已失效（parent=null），重连成功后将返回主菜单", "[reconnect] disconnect screen reference gone (parent=null), will return to main menu after reconnect" },
            { "【重连】服务器地址为空，取消自动重连", "[reconnect] server address empty, auto reconnect cancelled" },
            { "【重连】未记录上次服务器数据，跳过自动重连", "[reconnect] no last server data, auto reconnect skipped" },
            { "【重连】已达最大重连次数，停止自动重连", "[reconnect] max attempts reached, auto reconnect stopped" },
            { "【重连】用户已手动连接其他服务器，取消自动重连", "[reconnect] user joined another server manually, auto reconnect cancelled" },
            { "【重连】执行时已无服务器数据，取消自动重连", "[reconnect] no server data at execution, auto reconnect cancelled" },
            { "【重连】发起连接失败: ", "[reconnect] connect failed: " },
            { "【重连】已发起连接: ", "[reconnect] connecting to: " },
            { "【重连】", "[reconnect] " },
            { "替换断线原因文本失败（保留原文）: ", "replacing disconnect reason text failed (kept original): " },
            { "读取断线标题字段失败（MC 映射可能变化）: ", "reading disconnect title field failed (MC mappings may have changed): " },
            { "读取断线原因字段失败（MC 映射可能变化）: ", "reading disconnect reason field failed (MC mappings may have changed): " },

            // ===== 诊断 / 版本 =====
            { "【诊断】onConnected 时 Minecraft.getCurrentServer() 为 null（目标地址取自配置阶段 serverInfo）", "[diag] Minecraft.getCurrentServer() is null at onConnected (target taken from config-phase serverInfo)" },
            { "【诊断】读取 ViaFabricPlus 目标协议失败: ", "[diag] reading ViaFabricPlus target protocol failed: " },
            { "【诊断】ViaFabricPlus 目标协议(", "[diag] ViaFabricPlus target protocol(" },
            { "读取协议版本失败: ", "reading protocol version failed: " },
            { "读取注入时长失败（非 Agent 版属预期）: ", "reading inject duration failed (expected for non-Agent build): " },
            { "客户端原始协议版本: ", "client native protocol: " },
            { "ViaFabricPlus 目标协议: 未设置（可能使用自动检测）", "ViaFabricPlus target protocol: unset (auto-detect likely)" },
            { "ViaFabricPlus 目标协议: ", "ViaFabricPlus target protocol: " },
            { "ViaFabricPlus 版本: ", "ViaFabricPlus version: " },
            { "ViaFabricPlus 查询失败: ", "ViaFabricPlus query failed: " },
            { "ViaFabricPlus: 未安装（协议翻译将不可用）", "ViaFabricPlus: not installed (protocol translation unavailable)" },
            { "【Via】设置目标协议失败（不影响运行）: ", "[Via] setting target protocol failed (non-fatal): " },
            { "ViaErrorTolerance: 设置失败（不影响运行）: ", "ViaErrorTolerance: set failed (non-fatal): " },
            { "ViaErrorTolerance: 未找到 int 参数 setter（保持用户手动设置）", "ViaErrorTolerance: int-param setter not found (keeping manual setting)" },

            // ===== GUI / 杂项 =====
            { "【GUI】控制面板打开失败: ", "[GUI] panel open failed: " },
            { "【GUI】配置已恢复默认", "[GUI] config reset to defaults" },
            { "【GUI】打开目录失败: ", "[GUI] open folder failed: " },
            { "设置 headless=false 失败: ", "setting headless=false failed: " },
            { "Toast 显示失败: ", "toast display failed: " },
            { "渲染线程任务异常: ", "render thread task threw: " },
            { "Hook.onTick 异常（仅记录首次，后续静默）: ", "Hook.onTick threw (first only, then silent): " },
            { "onConnected 处理异常（不影响连接）: ", "onConnected threw (connection unaffected): " },
            { "[diag] 栈写入失败: ", "[diag] stack write failed: " },
            { "[diag] 栈已写入 logs/twinproxy_diag/skip_", "[diag] stack written to logs/twinproxy_diag/skip_" },
            { "[diag] dump failed: ", "[diag] dump failed: " },
            { "[diag] dump ", "[diag] dump " },

            // ===== 热重载 =====
            { "hotreload: 检测到 reload.flag, 触发重载", "hotreload: reload.flag detected, reloading" },
            { "hotreload: 插件加载失败(", "hotreload: plugin load failed (" },
            { "hotreload: 重载失败(保持当前策略): ", "hotreload: reload failed (keeping current strategy): " },
            { "hotreload: 策略已更新 -> ", "hotreload: strategy updated -> " },
            { "hotreload: 插件已加载 ", "hotreload: plugin loaded " },
            { "hotreload: 策略=", "hotreload: strategy=" },
    };

    /** 是否含中日韩统一表意文字（用来判断要不要走双语输出） */
    public static boolean hasCjk(String s) {
        if (s == null)
            return false;
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF)
                return true;
        }
        return false;
    }

    /* 中文 → 英文。模板 → 精确句 → 最长前缀 → 碎片清理。 */
    public static String toEnglish(String zh) {
        if (zh == null || zh.isEmpty())
            return zh;

        String tpl = matchTemplate(zh);
        if (tpl != null)
            return cleanSegments(tpl);

        String best = null;
        int bestLen = -1;
        for (String[] p : PAIRS) {
            if (zh.equals(p[0]))
                return cleanSegments(p[1]);
            if (zh.startsWith(p[0]) && p[0].length() > bestLen) {
                bestLen = p[0].length();
                best = p[1] + zh.substring(p[0].length());
            }
        }
        if (best != null)
            return cleanSegments(best);
        return zh;
    }

    private static String matchTemplate(String s) {
        for (String[] p : TPL) {
            String[] lits = p[0].split("\\{\\}", -1);
            if (lits.length < 2 || !s.startsWith(lits[0]))
                continue;
            java.util.ArrayList<String> vars = new java.util.ArrayList<String>();
            int pos = lits[0].length();
            boolean ok = true;
            for (int i = 1; i < lits.length; i++) {
                String lit = lits[i];
                if (lit.isEmpty()) {
                    vars.add(s.substring(pos, s.length()));
                    pos = s.length();
                    continue;
                }
                int idx = s.indexOf(lit, pos);
                if (idx < 0) {
                    ok = false;
                    break;
                }
                vars.add(s.substring(pos, idx));
                pos = idx + lit.length();
            }
            if (!ok || pos != s.length())
                continue;
            String[] elits = p[1].split("\\{\\}", -1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < elits.length; i++) {
                sb.append(elits[i]);
                if (i < vars.size())
                    sb.append(vars.get(i));
            }
            return sb.toString();
        }
        return null;
    }

    private static String cleanSegments(String en) {
        String s = en;
        for (String[] seg : SEGM) {
            if (s.indexOf(seg[0]) >= 0)
                s = s.replace(seg[0], seg[1]);
        }
        return s;
    }
}
