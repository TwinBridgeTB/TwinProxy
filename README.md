# TwinBridge

对外的名字是 TwinBridge，代码里还叫 TwinProxy。配置键、jar 名、日志前缀、注入目标目录全绑着这个词，改一遍容易漏，就没动。作者 TwinBridgeTB。

这东西会注入进程、会 UPX 加壳、会加密字符串，所以 EXE 大概率被杀软报毒。为什么、怎么自查、被拦了该怎么办，都写在 [`杀软误报说明.md`](杀软误报说明.md) 里（英文版 [ANTIVIRUS.md](ANTIVIRUS.md)），别一看到红框就把杀软关了。

这工具是给 EaseCation 做的。让 1.21.11 那边（Fabric 加 ViaFabricPlus）的客户端进 EaseCation 那个跑在网易 1.21.8 上的服务器。它家改了不少原版包结构，还带一批自定义实体和资源。跨版本时这些包原版客户端一行都解不动，这就是整个项目存在的原因。

干的事说起来很无聊：把一端的封包翻译成另一端能看懂的样子。1.21.8 和 1.21.11 的包 ID 是整体错开的，同一个号在这边是 `spawn_position`，到那边可能是别的什么，客户端解出来直接崩。中间得有东西按表把号换回去，换不动的扔掉，别让它把连接带走。

## 怎么摆的

```
	 B 客户端
	      |
	      |
S服务器──►D 转发──►A 客户端 
            （这个项目）
```

三段代码。

`TwinProxyMain` 是 C++ 那边。`injector\` 编出 EXE，找窗口、拉进程、把 DLL 反射注进去，顺带带个网页控制面板。`native\` 编出 DLL，正活在这儿：拦 netty 管线、改包 ID、按规则丢包、解码失败时兜住。

`TwinProxyMod\Src\Patch` 是 Fabric 下的 Mixin 版，`Src\Agent` 是原版启动时 `-javaagent` 织进去的 agentmain 版。逻辑一套。

`Src\Renderer` 是支线，把 `.geo` 模型（JEO 那格式）直接渲染进游戏，不走 Blockbench 转模。跟互通没直接关系，纯属自己想看。

三端共用一份 `TwinProxy.json`，路径写在 `paths.ini` 的 `[paths]` 段。

## 仓库里没有什么

先说清楚，免得误会：缺的不是"不能说的东西"，是别人的素材和自己机器上的东西。

实体几何和贴图没放。`Src\Renderer\assets` 那批 geo 和 png 是从 EaseCation 客户端资源包里提的，模型和贴图版权在人家手上，我只是拿来对照渲染，不能替他们二次分发。要用渲染器，自己从手上的客户端提一份，放到 `assets/twinproxypatch/{geo,anim,textures/entity}`。

资源包本体也没有。挑哪些命名空间是写死的，见 `TwinProxyMod\res-namespaces.txt`（ec、easecation、garden_pot 这些），但 `Res\assets` 里的文件得自己放。

ProGuard、UPX、ASM 的 jar 也没放，体积大，各有各的许可证。自己下：ProGuard 7.4.2 解到 `tools\proguard-7.4.2\`，要 `lib\proguard.jar`；UPX 解到 `tools\upx-4.2.4-win64\`，要 `upx.exe`；`asm-9.7.jar` 和 `asm-tree-9.7.jar` 丢在 `tools\` 根下。

签名证书更不放。带私钥的 pfx 进了公共仓库，等于把签名权送所有人，下面单独写怎么弄。

## 编译

先把环境变量设上，脚本里不写死盘符了。

```powershell
$env:MC_HOME   = "$env:APPDATA\.minecraft"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
$env:JDK17_HOME= "C:\Program Files\Java\jdk-17"   # ProGuard 的 -libraryjars 要用
$env:VS_HOME   = "C:\Program Files\Microsoft Visual Studio\2022\Community"
$env:CMAKE_EXE = "C:\Program Files\CMake\bin\cmake.exe"
$env:NINJA_EXE = "$env:VS_HOME\Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja\ninja.exe"
```

然后：

```powershell
powershell -ExecutionPolicy Bypass -File .\TwinProxyMain\scripts\build_all.ps1
```

它读 `gui.cpp` 里 `v1.2.9.7 · TwinBridgeTB` 那个串，末位 +1 当新版本。DLL 编完加密成 `dll_data.inc` 嵌进 EXE，EXE 加壳，再跑 ProGuard 和字符串加密，出 Mod、Agent、渲染器三个 jar。中间挂一步就停，不会给半成品。

只编一段也行：

```powershell
.\TwinProxyMod\build-agent.ps1
.\TwinProxyMod\build-fabric.ps1
.\TwinProxyMod\build-renderer.ps1
```

版本号四段，末位 +1，某段数到 9 进位，不能有两位数。1.0.8.9 的下一个是 1.0.9.0。附属 jar 跟主版本走，不单独编号。

## 签名

仓库不带证书。自己签一张：

```powershell
powershell -ExecutionPolicy Bypass -File .\TwinProxyMain\scripts\make_cert.ps1 -Password '自己设的口令'
```

它会在 `%APPDATA%\TwinProxy\codesign.pfx` 生成 CN=TwinBridgeTB 的自签名证书，顺手把公钥装进当前用户的受信任发布者，然后把要设的两个环境变量打给你。

```powershell
$env:TWINPROXY_PFX     = "$env:APPDATA\TwinProxy\codesign.pfx"
$env:TWINPROXY_PFX_PWD = '自己设的口令'
```

自签名只在自己机器上算数，别人下载照样弹"未知发布者"，绕不过。想让别人也不弹，得买 OV/EV 证书，个人项目不值当。README 写清楚，Release 附 SHA256 就够。

顺序别乱。DLL 先签，再加密成 `dll_data.inc` 嵌进 EXE；EXE 先 UPX 压，最后签。UPX 改字节，先签白签。DLL 重签后必须重新生成 inc，不然 EXE 里那份和外面的对不上。

## 配置

`TwinProxy.json` 里跟过滤有关的是这几块。

`policy.rules` 一条条写清对哪个包、哪个方向做什么（`drop` / `rewrite` / `pass`）。`policy.netease.blockMagicPackets` 是总开关，开了强制丢内置黑名单。`policy.netease.blockPacketIds` 自己加包号。`policy.mapper` 放类名映射，换版本主要改这里。`tolerance` 管解码失败时哪些包能吞、哪些必须断。

`.gitignore` 把 `paths.ini` 和 `TwinProxy.json` 排掉了，这俩必带本机路径，说不定还有你的服务器地址。第一次跑之前自己建一份。

## 现在能到哪

说清楚，免得有人以为这东西完美了。

`map_item_data` 在 1.21.11 是 NBT 结构，跨版本还原不了，只能整包吞掉，结果手上地图不刷新。不崩，也别指望能看到更新。

服务端有、B 端没有的数据域（附魔、生物群系、伤害类型这些）整块跳过，不重构。

A→B 上行方向的注入还没在真实连接上完整验证过，只跑了单侧收包。

渲染器只认静态模型和骨架动画，粒子没有。

## 最后

只适合用在自己有权限的服务器、或者自建环境做联调。拿去连别人家服务器，符不符合用户协议、会不会被封号，自己掂量，我不负责。仓库不含游戏本体资源，编译出来的 jar 要带素材得自己从合法持有的客户端里取。

## 许可证

源码 MIT，见 `LICENSE`。随便用、随便改，能商用，留个版权声明。

只覆盖我自己写的那部分。EaseCation 的资源包、网易客户端、Minecraft 本体都不在内，授权在各自权利人手上，别拿 MIT 当挡箭牌。

fork 之后想闭源卖，MIT 允许，我不拦，别挂我的名字。
