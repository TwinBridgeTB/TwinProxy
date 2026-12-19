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
# Windows SDK 路径：CMake 有时检测不到，自己找一遍。
# 顺序：显式环境变量 → vcvars64 留下的 WindowsSdkDir/WindowsSDKVersion → 注册表 KitsRoot10 → Install 目录里挑最大版本号。
if(DEFINED ENV{WINDOWS_SDK_INCLUDE} AND DEFINED ENV{WINDOWS_SDK_LIB})
    set(WINDOWS_SDK_INCLUDE "$ENV{WINDOWS_SDK_INCLUDE}")
    set(WINDOWS_SDK_LIB "$ENV{WINDOWS_SDK_LIB}")
elseif(DEFINED ENV{WindowsSdkDir} AND DEFINED ENV{WindowsSDKVersion})
    set(WINDOWS_SDK_INCLUDE "$ENV{WindowsSdkDir}Include/$ENV{WindowsSDKVersion}")
    set(WINDOWS_SDK_LIB "$ENV{WindowsSdkDir}Lib/$ENV{WindowsSDKVersion}")
else()
    set(WINDOWS_SDK_INCLUDE "")
    # SDK 不一定在系统盘，先问注册表（CMake 3.24 起才支持 WINDOWS_REGISTRY 查询）
    if(CMAKE_VERSION VERSION_GREATER_EQUAL 3.24)
        cmake_host_system_information(RESULT _sdk_root QUERY WINDOWS_REGISTRY
            "HKLM/SOFTWARE/Microsoft/Windows Kits/Installed Roots" VALUE KitsRoot10)
        if(_sdk_root)
            string(REGEX REPLACE "[/\\\\]+$" "" _sdk_root "${_sdk_root}")
        endif()
        if(_sdk_root AND EXISTS "${_sdk_root}/Include")
            file(GLOB _sdk_vers RELATIVE "${_sdk_root}/Include" "${_sdk_root}/Include/10.*")
            if(_sdk_vers)
                list(SORT _sdk_vers COMPARE NATURAL)
                list(GET _sdk_vers -1 _sdk_ver)
                set(WINDOWS_SDK_INCLUDE "${_sdk_root}/Include/${_sdk_ver}")
                set(WINDOWS_SDK_LIB "${_sdk_root}/Lib/${_sdk_ver}")
            endif()
        endif()
    endif()
    # 兜底：按默认安装位置猜一遍。注意 CMake 里带括号的环境变量名要转义
    if(WINDOWS_SDK_INCLUDE STREQUAL "")
        foreach(_sdk_root IN ITEMS "$ENV{ProgramFiles\(x86\)}/Windows Kits/10" "$ENV{ProgramW6432}/Windows Kits/10")
            if(EXISTS "${_sdk_root}/Include")
                file(GLOB _sdk_vers RELATIVE "${_sdk_root}/Include" "${_sdk_root}/Include/10.*")
                if(_sdk_vers)
                    list(SORT _sdk_vers COMPARE NATURAL)
                    list(GET _sdk_vers -1 _sdk_ver)
                    set(WINDOWS_SDK_INCLUDE "${_sdk_root}/Include/${_sdk_ver}")
                    set(WINDOWS_SDK_LIB "${_sdk_root}/Lib/${_sdk_ver}")
                    break()
                endif()
            endif()
        endforeach()
    endif()
    if(WINDOWS_SDK_INCLUDE STREQUAL "")
        message(FATAL_ERROR "找不到 Windows SDK。可设 WINDOWS_SDK_INCLUDE / WINDOWS_SDK_LIB 两个环境变量，分别指向 .../Include/<ver> 和 .../Lib/<ver>")
    endif()
endif()
message(STATUS "Windows SDK: ${WINDOWS_SDK_INCLUDE}")
include_directories(
    "${WINDOWS_SDK_INCLUDE}/um"
    "${WINDOWS_SDK_INCLUDE}/shared"
    "${WINDOWS_SDK_INCLUDE}/ucrt"
)
link_directories(
    "${WINDOWS_SDK_LIB}/um/x64"
    "${WINDOWS_SDK_LIB}/ucrt/x64"
)

# 产物输出目录。默认落在仓库里 TwinProxyMain 的上一级，-DPROXY_OUT_DIR=... 可覆盖。
set(PROXY_OUT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../产物" CACHE PATH "TwinProxy 产物输出目录")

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
