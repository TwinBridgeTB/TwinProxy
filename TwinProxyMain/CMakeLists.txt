cmake_minimum_required(VERSION 3.20)
project(TwinProxy LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# v1.1.7.2: 只保留 MSVC + Ninja 一条路径（build_all.ps1 走 vcvars64 + ninja）。
# 原 MinGW 交叉编译分支已于本版移除，如需恢复见 Temp\TwinProxyMain_trim_20261129。
if(NOT MSVC)
    message(FATAL_ERROR "TwinProxy 只支持 MSVC 构建：请用 TwinProxyMain\scripts\build_all.ps1")
endif()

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

# ---------------------------------------------------------------- DLL
# 源文件清单由 native/sources.txt 驱动，按职责分 bootstrap/logging/netty/rule_engine/jvm/world/b_server
file(STRINGS ${CMAKE_CURRENT_SOURCE_DIR}/native/sources.txt PROXY_NATIVE_SOURCES)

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
# 静态链接 CRT（/MT）：反射注入不经过系统 LoadLibrary，若用 /MD 会绑定
# javaw 进程里网易 JDK 自带的 2016 版 msvcp140.dll，其 _Mtx_destroy 存在
# 访问违例（0xc0000005 @0x18c34，见 Windows 事件日志）。/MT 后所有 CRT
# 调用内嵌进 TwinProxy1.21.8.dll，与网易进程的 msvcp140 完全隔离。
target_compile_options(MinecraftProxy_msvc PRIVATE /MT)
target_link_libraries(MinecraftProxy_msvc PRIVATE psapi ws2_32)
set_target_properties(MinecraftProxy_msvc PROPERTIES
    OUTPUT_NAME "TwinProxy1.21.8"
    RUNTIME_OUTPUT_DIRECTORY "${PROXY_OUT_DIR}"
    ARCHIVE_OUTPUT_DIRECTORY "${PROXY_OUT_DIR}")
# 反射注入用 LoadLibrary 加载，不需要导入库/导出文件，禁止生成 .lib/.exp
set_target_properties(MinecraftProxy_msvc PROPERTIES
    LINK_FLAGS "/NOIMPLIB /DEBUG:NONE /INCREMENTAL:NO")
add_custom_command(TARGET MinecraftProxy_msvc POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E rm -f
        "${PROXY_OUT_DIR}/TwinProxy1.21.8.exp")

# ---------------------------------------------------------------- EXE injector
# 与 native 同构——源文件清单由 injector/sources.txt 驱动，
# 公共头放 injector/include，按职责分 ui / core / inject / web / res 子目录。
# 新增源文件只改 sources.txt，不用动 CMakeLists。
file(STRINGS ${CMAKE_CURRENT_SOURCE_DIR}/injector/sources.txt INJECTOR_SOURCES)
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
    LINK_FLAGS "/subsystem:windows /MANIFESTUAC:\"level='requireAdministrator' uiAccess='false'\" /DEBUG:NONE /INCREMENTAL:NO")
