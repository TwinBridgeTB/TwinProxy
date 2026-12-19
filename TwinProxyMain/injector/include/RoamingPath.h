#pragma once
// v1.1.2.0: EXE 侧统一「真实用户 Roaming」取法。
#include <windows.h>
#include <shlobj.h>
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "ole32.lib")

inline bool TwinProxyGetRealRoamingA(char* out, size_t cap) {
    if (!out || cap == 0) return false;
    PWSTR path = nullptr;
    HRESULT hr = SHGetKnownFolderPath(FOLDERID_RoamingAppData, 0, nullptr, &path);
    if (FAILED(hr) || !path) return false;
    int n = WideCharToMultiByte(CP_ACP, 0, path, -1, out, (int)cap, nullptr, nullptr);
    CoTaskMemFree(path);
    return n > 0;
}
