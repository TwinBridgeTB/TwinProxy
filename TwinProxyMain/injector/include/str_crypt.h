#pragma once
// 编译期字符串加密（v1.2.2.2）
#include <cstddef>
#include <initializer_list>
#include <string>

namespace tpsec {

constexpr unsigned char kStrKey = 0xA7;

template <size_t N>
struct Enc {
    unsigned char d[N];
    constexpr Enc(const char (&s)[N]) : d() {
        for (size_t i = 0; i < N; ++i) {
            d[i] = static_cast<unsigned char>(
                static_cast<unsigned char>(s[i]) ^
                static_cast<unsigned char>(kStrKey + static_cast<unsigned char>(i * 31)));
        }
    }
};

inline std::string dec(const unsigned char* p, size_t n) {
    std::string s(n, '\0');
    for (size_t i = 0; i < n; ++i) {
        s[i] = static_cast<char>(
            p[i] ^ static_cast<unsigned char>(kStrKey + static_cast<unsigned char>(i * 31)));
    }
    return s;
}

// v1.2.2.4: 密文字节表版本。MSVC 在 /Od 下会把 TPS("...") 的源字面量原样留在
inline std::string decList(std::initializer_list<int> l) {
    std::string s(l.size(), '\0');
    size_t i = 0;
    for (int c : l) {
        s[i] = static_cast<char>(
            static_cast<unsigned char>(c) ^
            static_cast<unsigned char>(kStrKey + static_cast<unsigned char>(i * 31)));
        ++i;
    }
    return s;
}

} // namespace tpsec

#define TPS(s) (::tpsec::dec(::tpsec::Enc<sizeof(s)>(s).d, sizeof(s) - 1))
#define TPSD(...) (::tpsec::decList({__VA_ARGS__}))
