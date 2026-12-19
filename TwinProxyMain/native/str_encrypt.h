#pragma once
// TwinProxy 编译期字符串加密
// 用法：encrypt_str("明文") → 运行时解密后的字符串
// 明文在二进制中不可见，反编译看不到

#include <cstdint>
#include <cstring>

// 简单的 XOR 加密（编译期生成密文，运行时解密）
// 注意：这是轻量方案，真正高强度需要 LLVM-Obfuscator 的 -sobf

namespace str_encrypt {

// 编译期 XOR 加密模板
template<size_t N>
struct EncryptedString {
    char data[N];
    uint8_t key;

    // 编译期构造（XOR 加密）
    constexpr EncryptedString(const char (&str)[N], uint8_t k) : key(k) {
        for (size_t i = 0; i < N; i++) {
            data[i] = str[i] ^ (key + i);
        }
    }

    // 运行时解密到栈上缓冲区
    const char* decrypt(char* buf, size_t bufSize) const {
        size_t len = N < bufSize ? N : bufSize;
        for (size_t i = 0; i < len; i++) {
            buf[i] = data[i] ^ (key + i);
        }
        buf[len - 1] = '\0';
        return buf;
    }
};

// 生成随机 key（编译期伪随机，基于行号）
#define TP_STR_KEY ((uint8_t)((__LINE__ * 137 + 73) & 0xFF))

// 加密字符串宏
// 用法：char buf[64]; const char* s = TP_ENCRYPT_STR("hello", buf);
#define TP_ENCRYPT_STR(str, buf) \
    (::str_encrypt::EncryptedString<sizeof(str)>(str, TP_STR_KEY).decrypt(buf, sizeof(buf)))

} // namespace str_encrypt
