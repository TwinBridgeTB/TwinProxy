// ReflectiveInject.cpp - 反射式 DLL 注入（注入器侧）唯一实现
#include "ReflectiveInject.h"
#include "RuntimeControl.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#pragma comment(lib, "Advapi32.lib")

// v1.1.9.0: 反射加载前的 PE 结构体检
static DWORD Rva2Offset(DWORD dwRva, UINT_PTR uiBaseAddress);   // 定义在下方

static bool PeSanity(const void* buf, DWORD len) {
    if (!buf || len < sizeof(IMAGE_DOS_HEADER)) return false;
    const IMAGE_DOS_HEADER* dos = static_cast<const IMAGE_DOS_HEADER*>(buf);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return false;
    if (dos->e_lfanew < 0) return false;
    const DWORD ntOff = static_cast<DWORD>(dos->e_lfanew);
    if (ntOff + sizeof(IMAGE_FILE_HEADER) + 4 > len) return false;

    const IMAGE_NT_HEADERS* nt =
        reinterpret_cast<const IMAGE_NT_HEADERS*>(reinterpret_cast<const BYTE*>(buf) + ntOff);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return false;
    if (nt->OptionalHeader.Magic != 0x10B && nt->OptionalHeader.Magic != 0x20B) return false;

    const WORD nSec = nt->FileHeader.NumberOfSections;
    if (nSec == 0 || nSec > 96) return false;
    if (nt->FileHeader.SizeOfOptionalHeader < sizeof(IMAGE_OPTIONAL_HEADER32)) return false;

    const UINT_PTR secStart = reinterpret_cast<UINT_PTR>(buf) + ntOff + 4
                              + sizeof(IMAGE_FILE_HEADER) + nt->FileHeader.SizeOfOptionalHeader;
    const UINT_PTR bufEnd = reinterpret_cast<UINT_PTR>(buf) + len;
    if (secStart + static_cast<UINT_PTR>(nSec) * sizeof(IMAGE_SECTION_HEADER) > bufEnd) return false;

    const IMAGE_SECTION_HEADER* secs = reinterpret_cast<const IMAGE_SECTION_HEADER*>(secStart);
    for (WORD i = 0; i < nSec; ++i) {
        if (secs[i].SizeOfRawData == 0) continue;
        const UINT_PTR raw = static_cast<UINT_PTR>(secs[i].PointerToRawData);
        const UINT_PTR sz = static_cast<UINT_PTR>(secs[i].SizeOfRawData);
        if (raw > len || sz > len || raw + sz > len) return false;
    }

    // 导出表：RVA 必须落在文件内，三张表（names/functions/ordinals）都要放得下
    const DWORD expRva = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT].VirtualAddress;
    const DWORD expSize = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT].Size;
    if (expRva == 0 || expSize < sizeof(IMAGE_EXPORT_DIRECTORY)) return false;
    const DWORD expOff = Rva2Offset(expRva, (UINT_PTR)buf);
    if (expOff == 0 || expOff + sizeof(IMAGE_EXPORT_DIRECTORY) > len) return false;

    const IMAGE_EXPORT_DIRECTORY* exp =
        reinterpret_cast<const IMAGE_EXPORT_DIRECTORY*>(reinterpret_cast<const BYTE*>(buf) + expOff);
    const DWORD nNames = exp->NumberOfNames;
    if (nNames == 0 || nNames > 0xFFFF) return false;

    const DWORD nameRva = exp->AddressOfNames;
    const DWORD funcRva = exp->AddressOfFunctions;
    const DWORD ordRva = exp->AddressOfNameOrdinals;
    const DWORD nameOff = Rva2Offset(nameRva, (UINT_PTR)buf);
    const DWORD funcOff = Rva2Offset(funcRva, (UINT_PTR)buf);
    const DWORD ordOff = Rva2Offset(ordRva, (UINT_PTR)buf);
    if (!nameOff || !funcOff || !ordOff) return false;
    if (nameOff + static_cast<UINT_PTR>(nNames) * 4 > len) return false;
    if (funcOff + static_cast<UINT_PTR>(nNames) * 4 > len) return false;
    if (ordOff + static_cast<UINT_PTR>(nNames) * 2 > len) return false;

    // 每个名字的 RVA 也要在文件内（Rva2Offset 越界会返回 0，这里先筛掉）
    for (DWORD i = 0; i < nNames; ++i) {
        const DWORD rva = reinterpret_cast<const DWORD*>(reinterpret_cast<const BYTE*>(buf) + nameOff)[i];
        if (Rva2Offset(rva, (UINT_PTR)buf) == 0) return false;
    }
    return true;
}

// RVA → 文件偏移（反射加载器解析节表用）
static DWORD Rva2Offset(DWORD dwRva, UINT_PTR uiBaseAddress) {
    WORD wIndex = 0;
    PIMAGE_SECTION_HEADER pSectionHeader = NULL;
    PIMAGE_NT_HEADERS pNtHeaders = NULL;

    pNtHeaders = (PIMAGE_NT_HEADERS)(uiBaseAddress + ((PIMAGE_DOS_HEADER)uiBaseAddress)->e_lfanew);

    pSectionHeader = (PIMAGE_SECTION_HEADER)((UINT_PTR)(&pNtHeaders->OptionalHeader) + pNtHeaders->FileHeader.SizeOfOptionalHeader);

    if (dwRva < pSectionHeader[0].PointerToRawData)
        return dwRva;

    for (wIndex = 0; wIndex < pNtHeaders->FileHeader.NumberOfSections; wIndex++) {
        if (dwRva >= pSectionHeader[wIndex].VirtualAddress &&
            dwRva < (pSectionHeader[wIndex].VirtualAddress + pSectionHeader[wIndex].SizeOfRawData))
            return (dwRva - pSectionHeader[wIndex].VirtualAddress + pSectionHeader[wIndex].PointerToRawData);
    }

    return 0;
}

extern "C" {

DWORD GetReflectiveLoaderOffset(VOID *lpReflectiveDllBuffer) {
    UINT_PTR uiBaseAddress = 0;
    UINT_PTR uiExportDir = 0;
    UINT_PTR uiNameArray = 0;
    UINT_PTR uiAddressArray = 0;
    UINT_PTR uiNameOrdinals = 0;
    DWORD dwCounter = 0;
#ifdef WIN_X64
    DWORD dwCompiledArch = 2;
#else
    DWORD dwCompiledArch = 1;
#endif

    uiBaseAddress = (UINT_PTR)lpReflectiveDllBuffer;
    uiExportDir = uiBaseAddress + ((PIMAGE_DOS_HEADER)uiBaseAddress)->e_lfanew;

    if (((PIMAGE_NT_HEADERS)uiExportDir)->OptionalHeader.Magic == 0x010B) {
        if (dwCompiledArch != 1) return 0;
    } else if (((PIMAGE_NT_HEADERS)uiExportDir)->OptionalHeader.Magic == 0x020B) {
        if (dwCompiledArch != 2) return 0;
    } else {
        return 0;
    }

    uiNameArray = (UINT_PTR)&((PIMAGE_NT_HEADERS)uiExportDir)->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
    uiExportDir = uiBaseAddress + Rva2Offset(((PIMAGE_DATA_DIRECTORY)uiNameArray)->VirtualAddress, uiBaseAddress);
    uiNameArray = uiBaseAddress + Rva2Offset(((PIMAGE_EXPORT_DIRECTORY)uiExportDir)->AddressOfNames, uiBaseAddress);
    uiAddressArray = uiBaseAddress + Rva2Offset(((PIMAGE_EXPORT_DIRECTORY)uiExportDir)->AddressOfFunctions, uiBaseAddress);
    uiNameOrdinals = uiBaseAddress + Rva2Offset(((PIMAGE_EXPORT_DIRECTORY)uiExportDir)->AddressOfNameOrdinals, uiBaseAddress);

    dwCounter = ((PIMAGE_EXPORT_DIRECTORY)uiExportDir)->NumberOfNames;

    while (dwCounter--) {
        char *cpExportedFunctionName = (char *)(uiBaseAddress + Rva2Offset(DEREF_32(uiNameArray), uiBaseAddress));

        if (strstr(cpExportedFunctionName, "ReflectiveLoader") != NULL) {
            uiAddressArray = uiBaseAddress + Rva2Offset(((PIMAGE_EXPORT_DIRECTORY)uiExportDir)->AddressOfFunctions, uiBaseAddress);
            uiAddressArray += (DEREF_16(uiNameOrdinals) * sizeof(DWORD));
            return Rva2Offset(DEREF_32(uiAddressArray), uiBaseAddress);
        }

        uiNameArray += sizeof(DWORD);
        uiNameOrdinals += sizeof(WORD);
    }

    return 0;
}

HMODULE WINAPI LoadLibraryR(LPVOID lpBuffer, DWORD dwLength) {
    HMODULE hResult = NULL;
    DWORD dwReflectiveLoaderOffset = 0;
    DWORD dwOldProtect1 = 0;
    DWORD dwOldProtect2 = 0;
    REFLECTIVELOADER pReflectiveLoader = NULL;
    DLLMAIN pDllMain = NULL;

    if (lpBuffer == NULL || dwLength == 0) return NULL;
    // v1.1.9.0: 先体检再解析，截断/伪造的 DLL 直接拒绝
    if (!PeSanity(lpBuffer, dwLength)) {
        SetLastError(0xE1000006);   // DLL 结构不合法（截断或伪造）
        return NULL;
    }

    dwReflectiveLoaderOffset = GetReflectiveLoaderOffset(lpBuffer);
    if (dwReflectiveLoaderOffset != 0) {
        pReflectiveLoader = (REFLECTIVELOADER)((UINT_PTR)lpBuffer + dwReflectiveLoaderOffset);

        if (VirtualProtect(lpBuffer, dwLength, PAGE_EXECUTE_READWRITE, &dwOldProtect1)) {
            pDllMain = (DLLMAIN)pReflectiveLoader();
            if (pDllMain != NULL) {
                if (!pDllMain(NULL, DLL_QUERY_HMODULE, &hResult))
                    hResult = NULL;
            }
            VirtualProtect(lpBuffer, dwLength, dwOldProtect1, &dwOldProtect2);
        }
    }

    return hResult;
}

HANDLE WINAPI LoadRemoteLibraryR(HANDLE hProcess, LPVOID lpBuffer, DWORD dwLength,
                                LPVOID lpParameter, LPVOID *lpRemoteBufferOut) {
    LPVOID lpRemoteLibraryBuffer = NULL;
    LPTHREAD_START_ROUTINE lpReflectiveLoader = NULL;
    HANDLE hThread = NULL;
    DWORD dwReflectiveLoaderOffset = 0;
    DWORD dwThreadId = 0;

    if (lpRemoteBufferOut) *lpRemoteBufferOut = NULL;

    do {
        if (!hProcess || !lpBuffer || !dwLength) {
            SetLastError(0xE1000001);   // 入参无效
            break;
        }

        // v1.1.9.0: 远程注入前同样先体检，避免把坏镜像写进目标进程再崩
        if (!PeSanity(lpBuffer, dwLength)) {
            SetLastError(0xE1000006);   // DLL 结构不合法（截断或伪造）
            break;
        }

        dwReflectiveLoaderOffset = GetReflectiveLoaderOffset(lpBuffer);
        if (!dwReflectiveLoaderOffset) {
            SetLastError(0xE1000002);   // DLL 中找不到 ReflectiveLoader 导出
            break;
        }

        lpRemoteLibraryBuffer = VirtualAllocEx(hProcess, NULL, dwLength, MEM_RESERVE | MEM_COMMIT, PAGE_EXECUTE_READWRITE);
        if (!lpRemoteLibraryBuffer) {
            SetLastError(0xE1000003);   // 远程内存分配失败
            break;
        }

        if (!WriteProcessMemory(hProcess, lpRemoteLibraryBuffer, lpBuffer, dwLength, NULL)) {
            SetLastError(0xE1000004);   // 写入远程内存失败
            break;
        }

        lpReflectiveLoader = (LPTHREAD_START_ROUTINE)((ULONG_PTR)lpRemoteLibraryBuffer + dwReflectiveLoaderOffset);

        hThread = CreateRemoteThread(hProcess, NULL, 1024 * 1024, lpReflectiveLoader, lpParameter, 0, &dwThreadId);
        if (!hThread) {
            SetLastError(0xE1000005);   // 创建远程线程失败
            break;
        }
    } while (0);

    // v1.0.8.7: 把远程缓冲区地址交给调用方,ReflectiveLoader 映射完 DLL 后
    // 这块原始镜像缓冲区不再被引用，调用方在线程结束后必须 VirtualFreeEx，
    // 否则每次注入泄漏 ~1MB PAGE_EXECUTE_READWRITE 远程内存。
    if (lpRemoteBufferOut) *lpRemoteBufferOut = lpRemoteLibraryBuffer;

    return hThread;
}

FARPROC WINAPI GetProcAddressR(HANDLE hModule, LPCSTR lpProcName) {
    UINT_PTR uiLibraryAddress = 0;
    FARPROC fpResult = NULL;

    if (hModule == NULL) return NULL;

    uiLibraryAddress = (UINT_PTR)hModule;

    {
        UINT_PTR uiAddressArray = 0;
        UINT_PTR uiNameArray = 0;
        UINT_PTR uiNameOrdinals = 0;
        PIMAGE_NT_HEADERS pNtHeaders = NULL;
        PIMAGE_DATA_DIRECTORY pDataDirectory = NULL;
        PIMAGE_EXPORT_DIRECTORY pExportDirectory = NULL;

        pNtHeaders = (PIMAGE_NT_HEADERS)(uiLibraryAddress + ((PIMAGE_DOS_HEADER)uiLibraryAddress)->e_lfanew);
        pDataDirectory = (PIMAGE_DATA_DIRECTORY)&pNtHeaders->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
        pExportDirectory = (PIMAGE_EXPORT_DIRECTORY)(uiLibraryAddress + pDataDirectory->VirtualAddress);

        uiAddressArray = (uiLibraryAddress + pExportDirectory->AddressOfFunctions);
        uiNameArray = (uiLibraryAddress + pExportDirectory->AddressOfNames);
        uiNameOrdinals = (uiLibraryAddress + pExportDirectory->AddressOfNameOrdinals);

        if (IS_INTRESOURCE(lpProcName)) {
            uiAddressArray += ((IMAGE_ORDINAL((ULONG_PTR)lpProcName) - pExportDirectory->Base) * sizeof(DWORD));
            fpResult = (FARPROC)(uiLibraryAddress + DEREF_32(uiAddressArray));
        } else {
            DWORD dwCounter = pExportDirectory->NumberOfNames;
            while (dwCounter--) {
                char *cpExportedFunctionName = (char *)(uiLibraryAddress + DEREF_32(uiNameArray));

                if (strcmp(cpExportedFunctionName, lpProcName) == 0) {
                    uiAddressArray += (DEREF_16(uiNameOrdinals) * sizeof(DWORD));
                    fpResult = (FARPROC)(uiLibraryAddress + DEREF_32(uiAddressArray));
                    break;
                }

                uiNameArray += sizeof(DWORD);
                uiNameOrdinals += sizeof(WORD);
            }
        }
    }

    return fpResult;
}

} // extern "C"

// 注入主流程（原 Inject.cpp）
#define BREAK_WITH_ERROR(e) { snprintf(outMessage, maxLen, "[-] %s. Error=%lu", e, GetLastError()); bReturnValue = FALSE; break; }

BOOL DoInject(DWORD dwProcessId, const char* cpDllFile, char* outMessage, int maxLen) {
    int resumed = TryResumeProxy(dwProcessId);
    if (resumed != 0) {
        snprintf(outMessage, maxLen, resumed > 0
            ? "[+] Reactivation requested for resident proxy in process %lu. Disk DLL was NOT loaded; restart A to apply a new build."
            : "[-] Could not signal resident proxy in process %lu.", dwProcessId);
        return resumed > 0;
    }

    HANDLE hFile = NULL;
    HANDLE hModule = NULL;
    HANDLE hProcess = NULL;
    HANDLE hToken = NULL;
    LPVOID lpBuffer = NULL;
    LPVOID lpRemoteBuffer = NULL;
    DWORD dwLength = 0;
    DWORD dwBytesRead = 0;
    TOKEN_PRIVILEGES priv = {0};
    BOOL bReturnValue = TRUE;

    do {
        hFile = CreateFileA(cpDllFile, GENERIC_READ, 0, NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
        if (hFile == INVALID_HANDLE_VALUE)
            BREAK_WITH_ERROR("Failed to open the DLL file");

        dwLength = GetFileSize(hFile, NULL);
        if (dwLength == INVALID_FILE_SIZE || dwLength == 0)
            BREAK_WITH_ERROR("Failed to get the DLL file size");

        lpBuffer = HeapAlloc(GetProcessHeap(), 0, dwLength);
        if (!lpBuffer)
            BREAK_WITH_ERROR("Failed to allocate buffer");

        if (ReadFile(hFile, lpBuffer, dwLength, &dwBytesRead, NULL) == FALSE)
            BREAK_WITH_ERROR("Failed to read the DLL file");
        if (dwBytesRead != dwLength)   // v1.0.7.2: 短读校验，防止注入截断的 DLL
            BREAK_WITH_ERROR("Short read while reading the DLL file");

        if (OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &hToken)) {
            priv.PrivilegeCount = 1;
            priv.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;

            if (LookupPrivilegeValue(NULL, SE_DEBUG_NAME, &priv.Privileges[0].Luid))
                AdjustTokenPrivileges(hToken, FALSE, &priv, 0, NULL, NULL);

            CloseHandle(hToken);
        }

        hProcess = OpenProcess(PROCESS_CREATE_THREAD | PROCESS_QUERY_INFORMATION | PROCESS_VM_OPERATION |
                               PROCESS_VM_WRITE | PROCESS_VM_READ, FALSE, dwProcessId);
        if (!hProcess)
            BREAK_WITH_ERROR("Failed to open the target process");

        hModule = LoadRemoteLibraryR(hProcess, lpBuffer, dwLength, NULL, &lpRemoteBuffer);
        if (!hModule)
            BREAK_WITH_ERROR("Failed to inject the DLL");

        snprintf(outMessage, maxLen, "[+] Injected the DLL into process %lu successfully.", dwProcessId);

        // v1.0.3.0 (M1): 远程线程句柄改为有界等待。原 -1 无限等待在
        // DLL 入口卡死时会把注入器整个挂死；30s 超时后照样清理句柄返回。
        if (WaitForSingleObject(hModule, 30000) == WAIT_TIMEOUT)
            snprintf(outMessage, maxLen, "[!] Injected thread still running after 30s; detaching handle");
        CloseHandle(hModule);

        // v1.0.8.7: 远程线程已结束，释放反射加载器留下的原始镜像缓冲区
        if (lpRemoteBuffer)
            VirtualFreeEx(hProcess, lpRemoteBuffer, 0, MEM_RELEASE);

    } while (0);

    // v1.1.9.0: 失败路径也要回收远程镜像缓冲。
    if (!bReturnValue && lpRemoteBuffer && hProcess)
        VirtualFreeEx(hProcess, lpRemoteBuffer, 0, MEM_RELEASE);

    if (lpBuffer) HeapFree(GetProcessHeap(), 0, lpBuffer);
    if (hFile != INVALID_HANDLE_VALUE && hFile != NULL) CloseHandle(hFile);
    if (hProcess) CloseHandle(hProcess);

    return bReturnValue;
}
