#pragma once
// TwinProxy 混淆单元

#include <string>

// 控制流混淆（手动版）

// 虚假分支：永远走真分支，但反编译看到两个分支
#define TP_FAKE_BRANCH() \
    do { \
        int _tp_fake = (int)(__LINE__ * 1664525 + 1013904223); \
        if (_tp_fake < 0) { \
            /* 永远不会走到这里，但反编译能看到 */ \
            _tp_fake = 0; \
        } \
    } while(0)

// 虚假变量：插入无意义的局部变量，干扰反编译
#define TP_FAKE_VAR(name) \
    volatile int _tp_fake_##name = (int)(__LINE__ * 2654435761u)

// 虚假跳转：插入永远不会执行的 goto 块
#define TP_FAKE_BLOCK(label) \
    if (0) { goto label; } \
    label: ;

// 组合宏：在函数开头插入一段混淆代码
#define TP_OBFUSCATE_ENTRY() \
    TP_FAKE_BRANCH(); \
    TP_FAKE_VAR(a); \
    TP_FAKE_VAR(b); \
    TP_FAKE_BLOCK(tp_fake_end_##__LINE__)

//  运行时随机命名

// 生成由 minWords~maxWords 个单词拼接的类名（词表见 obfuscate.cpp 的 kWords）
std::string GenerateRandomClassName(int minWords = 2, int maxWords = 3);

// 拼成 JVM 内部名：internalPackage/SimpleName
std::string MakeInternalName(const std::string& internalPackage,
                             const std::string& simpleName);

// 进程内唯一的随机包名（首次调用时生成并缓存，后续返回同一份）
const std::string& GetTrampolinePackage();
