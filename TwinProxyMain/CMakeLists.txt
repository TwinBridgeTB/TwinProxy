cmake_minimum_required(VERSION 3.20)
project(TwinProxy LANGUAGES CXX RC)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# ---------------------------------------------------------------- 工具链分支
# MSVC + Ninja 是交付路径（build_all.ps1 走 vcvars64 + ninja），保持原行为不变。
# MinGW-w64 是云主机（Linux + mingw-w64）交叉编译做逻辑验证的路径：
#   产物能注入、能跑，但不加固（无 UPX / 无 ASM 字符串加密 / 无签名）。
#
# 交叉编译用法：
#   cmake -S . -B build-mingw -DCMAKE_TOOLCHAIN_FILE=cmake/toolchain-mingw-x64.cmake
#   cmake --build build-mingw -j
# 或用一键脚本 scripts/build_mingw.sh
if(MSVC)
    set(TP_TOOLCHAIN msvc)
elseif(MINGW)
    set(TP_TOOLCHAIN mingw)
else()
    message(FATAL_ERROR "TwinProxy 只支持 MSVC 或 MinGW-w64 构建：本地交付用 TwinProxyMain\\scripts\\build_all.ps1，Linux 交叉编译用 scripts/build_mingw.sh")
endif()

if(TP_TOOLCHAIN STREQUAL "msvc")
    add_compile_options(/utf-8)
    # 手动添加 Windows SDK 路径（CMake 有时候检测不到）
    set(WINDOWS_SDK_INCLUDE "D:/Windows Kits/10/Include/10.0.26100.0")
    set(WINDOWS_SDK_LIB "D:/Windows Kits/10/Lib/10.0.26100.0")
    include_directories(
        "${WINDOWS_SDK_INCLUDE}/um"
        "${WINDOWS_SDK_INCLUDE}/shared"
        "${WINDOWS_SDK_INCLUDE}/ucrt"
    )
    link_directories(
        "${WINDOWS_SDK_LIB}/um/x64"
        "${WINDOWS_SDK_LIB}/ucrt/x64"
    )
    # 产物输出目录。CACHE 变量：命令行 -DPROXY_OUT_DIR=... 可覆盖（编译验证时导到临时目录用）
    set(PROXY_OUT_DIR "D:/Administrator/mc/1.21.8injector/TwinProxy/产物" CACHE PATH "TwinProxy 产物输出目录")
    # 静态 CRT（/MT）
    set(TP_STATIC_CRT_TARGET_OPTIONS /MT)
    set(TP_STATIC_CRT_LINK_OPTIONS "")
    set(TP_STATIC_CRT_LINK_STR "")
    set(TP_DLL_LINK_FLAGS "/NOIMPLIB /DEBUG:NONE /INCREMENTAL:NO")
    set(TP_EXE_LINK_FLAGS "/subsystem:windows /MANIFESTUAC:\"level='requireAdministrator' uiAccess='false'\" /DEBUG:NONE /INCREMENTAL:NO")
else()
    # ---- MinGW-w64 交叉编译 ----
    # /MT 的等价物：静态链 libgcc / libstdc++，产物不依赖宿主 libgcc_s / libstdc++-6.dll
    set(TP_STATIC_CRT_TARGET_OPTIONS "")
    set(TP_STATIC_CRT_LINK_OPTIONS -static -static-libgcc -static-libstdc++)
    # LINK_FLAGS 是按空格分词的字符串属性，list 必须先用空格拼平，否则会变成 -static;-static-libgcc
    string(REPLACE ";" " " TP_STATIC_CRT_LINK_STR "${TP_STATIC_CRT_LINK_OPTIONS}")
    # 源码与执行字符集固定 UTF-8（等价 /utf-8），避免中文日志文案在 mingw 下被当 ANSI
    add_compile_options(-finput-charset=UTF-8 -fexec-charset=UTF-8)
    # 已知噪音：obfuscate.h 的整数溢出、.tpck 段的 __declspec(allocate) 不被 mingw 识别
    add_compile_options(-Wno-attributes -Wno-overflow)
    set(TP_DLL_LINK_FLAGS "-Wl,--enable-stdcall-fixup ${TP_STATIC_CRT_LINK_STR}")
    # 无 MANIFESTUAC：mingw 没有等价的链接开关，UAC 提权清单只能靠 .rc 嵌 RT_MANIFEST，
    # 验证版不嵌，双击注入会以普通权限跑（已知差异，不影响逻辑验证）
    # -municode：injector 入口是 wWinMain，不开启它 CRT 会去找 WinMain 导致链接失败
    set(TP_EXE_LINK_FLAGS "-municode -Wl,--subsystem,windows -Wl,--enable-stdcall-fixup ${TP_STATIC_CRT_LINK_STR}")
    set(PROXY_OUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/out" CACHE PATH "TwinProxy 产物输出目录(mingw)")
endif()

# sources.txt 是 UTF-8 带 BOM 的，CMake 会把 BOM 读进第一条路径，先洗一遍
function(tp_read_sources LISTFILE OUTVAR)
    file(STRINGS "${LISTFILE}" _lines)
    # CMake 不支持 \x 转义，用 string(ASCII) 造出 UTF-8 BOM 三字节
    string(ASCII 239 187 191 _TP_BOM)
    set(_clean "")
    foreach(_l IN LISTS _lines)
        string(STRIP "${_l}" _l)
        string(REPLACE "${_TP_BOM}" "" _l "${_l}")
        string(STRIP "${_l}" _l)
        if(NOT _l STREQUAL "")
            list(APPEND _clean "${_l}")
        endif()
    endforeach()
    set(${OUTVAR} "${_clean}" PARENT_SCOPE)
endfunction()

# ---------------------------------------------------------------- DLL
# 源文件清单由 native/sources.txt 驱动，按职责分 bootstrap/logging/netty/rule_engine/jvm/world/b_server
tp_read_sources(${CMAKE_CURRENT_SOURCE_DIR}/native/sources.txt PROXY_NATIVE_SOURCES)

add_library(MinecraftProxy_msvc SHARED ${PROXY_NATIVE_SOURCES}
    native/version.rc)
target_include_directories(MinecraftProxy_msvc PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/native
    ${CMAKE_CURRENT_SOURCE_DIR}/native/include)
target_compile_definitions(MinecraftProxy_msvc PRIVATE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    REFLECTIVEDLLINJECTION_CUSTOM_DLLMAIN
    WIN_X64
    _CRT_SECURE_NO_WARNINGS
    _WIN32_WINNT=0x0A00
    WINVER=0x0A00)
# 静态链接 CRT（MSVC /MT）：反射注入不经过系统 LoadLibrary，若用 /MD 会绑定
# javaw 进程里网易 JDK 自带的 2016 版 msvcp140.dll，其 _Mtx_destroy 存在
# 访问违例（0xc0000005 @0x18c34，见 Windows 事件日志）。/MT 后所有 CRT
# 调用内嵌进 TwinProxy1.21.8.dll，与网易进程的 msvcp140 完全隔离。
target_compile_options(MinecraftProxy_msvc PRIVATE ${TP_STATIC_CRT_TARGET_OPTIONS})
target_link_libraries(MinecraftProxy_msvc PRIVATE psapi ws2_32)
set_target_properties(MinecraftProxy_msvc PROPERTIES
    OUTPUT_NAME "TwinProxy1.21.8"
    # mingw 默认给 SHARED 加 lib 前缀，注入器按名字找 TwinProxy1.21.8.dll，必须去掉
    PREFIX ""
    RUNTIME_OUTPUT_DIRECTORY "${PROXY_OUT_DIR}"
    ARCHIVE_OUTPUT_DIRECTORY "${PROXY_OUT_DIR}")
# 反射注入用 LoadLibrary 加载，不需要导入库/导出文件，禁止生成 .lib/.exp
set_target_properties(MinecraftProxy_msvc PROPERTIES
    LINK_FLAGS "${TP_DLL_LINK_FLAGS}")
add_custom_command(TARGET MinecraftProxy_msvc POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E rm -f
        "${PROXY_OUT_DIR}/TwinProxy1.21.8.exp"
        "${PROXY_OUT_DIR}/TwinProxy1.21.8.lib"
        "${PROXY_OUT_DIR}/libTwinProxy1.21.8.dll.a")

# ---------------------------------------------------------------- EXE injector
# 与 native 同构——源文件清单由 injector/sources.txt 驱动，
# 公共头放 injector/include，按职责分 ui / core / inject / web / res 子目录。
# 新增源文件只改 sources.txt，不用动 CMakeLists。
tp_read_sources(${CMAKE_CURRENT_SOURCE_DIR}/injector/sources.txt INJECTOR_SOURCES)

add_executable(reflective_injector ${INJECTOR_SOURCES}
    injector/res/icon.rc)
target_include_directories(reflective_injector PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/injector
    ${CMAKE_CURRENT_SOURCE_DIR}/injector/include)
target_compile_definitions(reflective_injector PRIVATE
    NOMINMAX
    WIN_X64
    _CRT_SECURE_NO_WARNINGS
    _WIN32_WINNT=0x0A00
    WINVER=0x0A00)
target_link_libraries(reflective_injector PRIVATE advapi32 iphlpapi msimg32 dwmapi ws2_32 psapi)
set_target_properties(reflective_injector PROPERTIES
    OUTPUT_NAME "TwinProxy"
    RUNTIME_OUTPUT_DIRECTORY "${PROXY_OUT_DIR}")
# /MANIFESTUAC: 双击即请求管理员权限（UAC），避免注入 Error=1300 权限不足
set_target_properties(reflective_injector PROPERTIES
    LINK_FLAGS "${TP_EXE_LINK_FLAGS}")
