# TwinProxyPatch Fabric obfuscation config (ProGuard 7.4.2)
# Rename-only obfuscation (no shrink, no optimize) - bytecode behavior unchanged.

-dontshrink
-dontoptimize
-dontusemixedcaseclassnames

# Keep annotations (Mixin @Mixin/@Overwrite/@Shadow/@Inject rely on runtime reflection)
-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod

# v1.2.2.8: 剥离调试信息。
# 原来 keep 了 SourceFile,LineNumberTable——反编译出来每条异常/每个方法都带
# "PatchCore.java:123" 这样的原始定位，等于免费送了源码目录结构。
# 现在删掉这两个属性，并把所有类的 SourceFile 统一改写成 SourceFile，
# 反编译结果只剩类名(已混淆)和一个无意义的文件名。
-renamesourcefileattribute SourceFile

# v1.2.2.8: 不同类的同名成员不再复用同一混淆名，避免通过"同名成员出现在多个类"
# 反推类之间的关系（尤其对 policy/hotreload 这类语义明显的包）。
-useuniqueclassmembernames

# ---- Classes that MUST keep original names/members ----

# 1) Fabric entrypoint: fabric.mod.json instantiates by class name (string reference, cannot be obfuscated);
#    keep class name + public no-arg ctor + onInitializeClient() (both called reflectively by Fabric Loader)
-keep class com.twinproxypatch.TwinProxyPatch { public <init>(); public void onInitializeClient(); }

# 2) Mixin classes: loaded by class name from mixins.twinproxypatch.json (string reference);
#    @Shadow/@Overwrite/@Inject method signatures match intermediary names, members must not be obfuscated
-keep class com.twinproxypatch.mixin.** { *; }

# 3) Config class: Gson fromJson binds FIELDS reflectively by name (outer + all nested).
#    Only field names must be kept - class names CAN be obfuscated (compile-time references update automatically).
-keepclassmembers class com.twinproxypatch.PatchConfig { <fields>; }
-keepclassmembers class com.twinproxypatch.PatchConfig$** { <fields>; }

# v1.2.1.6: LogTexts 整体保留原名（类名 + toEnglish/hasCjk 方法名）。
#   原因：agent jar 里的 PatchLog 会被游戏 classloader 加载，它静态引用
#   com.twinproxypatch.LogTexts。mod jar 若把这个类改名，游戏侧就解析不到，
#   连接阶段直接 NoClassDefFoundError，Netty 关闭通道，表现为连不上服务器。
#   两边（agent + fabric）都 keep 后，两个 jar 里都存在同名同类方法，
#   跨 classloader 也能解析到。
-keep class com.twinproxypatch.LogTexts { *; }

# 4) Policy rule engine (v1.0.8.4): enum names are serialized to/from JSON by NAME
#    ("type":"packet_id", "action":"drop"). If obfuscated, fromName() falls back to PASS
#    and ALL drop rules silently become pass-through - a fatal behavior change.
#    Keep class names + all members of the policy package (7 classes, negligible obfuscation cost).
-keep class com.twinproxypatch.policy.** { *; }

# 5) Agent 注入桥接类（v1.3.2.6）:
#    AgentTransformer 向 MC 类注入的是硬编码字节码（类名/方法名是 ASM 字符串常量，
#    ProGuard 不改写字符串内容）。注入点现在直接是 Hook 的静态方法，
#    Hook 必须编进 mod jar（Knot 只看得到 mod jar 和游戏自身的类），
#    类名 + 7 个静态方法签名必须原样，否则 MC 侧链接报
#    "hasn't been exposed to the game" / NoClassDefFoundError。
-keep class com.twinproxypatch.agent.Hook {
    public static void onTick(java.lang.Object);
    public static void onPipeline(java.lang.Object, java.lang.Object);
    public static java.lang.Object decode(java.lang.Object, java.lang.Object);
    public static void decodeOuter(java.lang.Object, java.lang.Object, java.lang.Object, java.lang.Object);
    public static void handleRegistryData(java.lang.Object, java.lang.Object);
    public static void handleUpdateTags(java.lang.Object, java.lang.Object);
    public static void onDisconnectedInit(java.lang.Object);
}

# 6) 热重载策略层（v1.0.8.6）:
#    - PatchStrategy 接口：外部插件 jar 独立编译 implements 本接口，类名+方法签名必须原样，
#      否则已加载插件解析失败（NoSuchMethodError / ClassCastException）。
#    - StrategyGateway/StrategyLoader/HotReloadDaemon：被 Hook 直接引用 + 反射 Class.forName
#      ("com.twinproxypatch.hotreload.StrategyImpl")，全包 keep 最稳（仅 5 个类，成本可忽略）。
-keep class com.twinproxypatch.hotreload.** { *; }

# 7) DLL rewrite 桥（v1.1.1.2）:
#    DLL（C++）用 JNI FindClass("com.twinproxypatch.NoopBridge") +
#    GetStaticMethodID("makeNoop") 按字符串常量调用；类名+方法名一旦被混淆，
#    DLL 侧 rewrite 直接失效（降级 drop）。必须原样保留。
-keep class com.twinproxypatch.NoopBridge { public static <methods>; }

# 8) 核心类加密（v1.2.9.3）:
#    EncLoader 靠字符串常量找 tpx/<全限定名>.bin，ProGuard 不改写字符串内容，
#    因此实现类名必须原样保留（空壳里的字符串写死了它）。
#    TranslationC / McMapperC 的 class 在打包最后一步被换成密文。
-keep class com.twinproxypatch.EncLoader { *; }
-keep class com.twinproxypatch.TranslationC { public static *; }
-keep class com.twinproxypatch.policy.McMapperC { *; }
#    StringDecrypt 的调用点是被加密进 tpx/*.bin 的旧名字节码（ProGuard 之前生成），
#    ProGuard 一改名两边就对不上，运行期 ClassNotFoundException → 收踢人包必崩。
-keep class com.twinproxypatch.StringDecrypt { *; }
-keepclassmembers class com.twinproxypatch.StringDecrypt { *; }
