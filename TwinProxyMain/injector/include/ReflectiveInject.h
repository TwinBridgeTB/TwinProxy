// ReflectiveInject.h - 反射式 DLL 注入（注入器侧）唯一头文件
#ifndef _TWINPROXY_REFLECTIVEINJECT_H
#define _TWINPROXY_REFLECTIVEINJECT_H

#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#define DLL_QUERY_HMODULE 6

#define DEREF(name)      *(UINT_PTR *)(name)
#define DEREF_64(name)   *(DWORD64 *)(name)
#define DEREF_32(name)   *(DWORD *)(name)
#define DEREF_16(name)   *(WORD *)(name)
#define DEREF_8(name)    *(BYTE *)(name)

typedef ULONG_PTR(WINAPI *REFLECTIVELOADER)(VOID);
typedef BOOL(WINAPI *DLLMAIN)(HINSTANCE, DWORD, LPVOID);

#define DLLEXPORT __declspec(dllexport)

#ifdef __cplusplus
extern "C" {
#endif

DWORD GetReflectiveLoaderOffset(VOID *lpReflectiveDllBuffer);
HMODULE WINAPI LoadLibraryR(LPVOID lpBuffer, DWORD dwLength);
HANDLE WINAPI LoadRemoteLibraryR(HANDLE hProcess, LPVOID lpBuffer, DWORD dwLength,
                                 LPVOID lpParameter, LPVOID *lpRemoteBufferOut);
FARPROC WINAPI GetProcAddressR(HANDLE hModule, LPCSTR lpProcName);

#ifdef __cplusplus
}
#endif

// 注入入口（cli.cpp 里 write_embedded_dll 供 DLL 路径，gui.cpp 起线程调用）。
BOOL DoInject(DWORD dwProcessId, const char* cpDllFile, char* outMessage, int maxLen);

#endif
