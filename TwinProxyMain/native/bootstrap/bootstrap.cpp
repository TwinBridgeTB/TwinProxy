#include "ReflectiveLoader.h"
#include "../jni/jni_strings.h"

HINSTANCE hAppInstance = NULL;

#if !defined(_MSC_VER) && !defined(_ReturnAddress)
#define _ReturnAddress() __builtin_return_address(0)
#endif
#pragma intrinsic( _ReturnAddress )

__declspec(noinline) ULONG_PTR caller(VOID) { return (ULONG_PTR) _ReturnAddress(); }

extern "C" {

#ifdef REFLECTIVEDLLINJECTION_VIA_LOADREMOTELIBRARYR
DLLEXPORT ULONG_PTR WINAPI ReflectiveLoader(LPVOID lpParameter)
#else
DLLEXPORT ULONG_PTR WINAPI ReflectiveLoader(VOID)
#endif
{

	LOADLIBRARYA pLoadLibraryA = NULL;
	GETPROCADDRESS pGetProcAddress = NULL;
	VIRTUALALLOC pVirtualAlloc = NULL;
	NTFLUSHINSTRUCTIONCACHE pNtFlushInstructionCache = NULL;

	USHORT usCounter;

	ULONG_PTR uiLibraryAddress;

	ULONG_PTR uiBaseAddress;

	ULONG_PTR uiAddressArray;
	ULONG_PTR uiNameArray;
	ULONG_PTR uiExportDir;
	ULONG_PTR uiNameOrdinals;
	DWORD dwHashValue;

	ULONG_PTR uiHeaderValue;
	ULONG_PTR uiValueA;
	ULONG_PTR uiValueB;
	ULONG_PTR uiValueC;
	ULONG_PTR uiValueD;
	ULONG_PTR uiValueE;

	uiLibraryAddress = caller();

	while (TRUE) {
		if (((PIMAGE_DOS_HEADER) uiLibraryAddress)->e_magic == IMAGE_DOS_SIGNATURE) {
			uiHeaderValue = ((PIMAGE_DOS_HEADER) uiLibraryAddress)->e_lfanew;

			if (uiHeaderValue >= sizeof(IMAGE_DOS_HEADER) && uiHeaderValue < 1024) {
				uiHeaderValue += uiLibraryAddress;

				if (((PIMAGE_NT_HEADERS) uiHeaderValue)->Signature == IMAGE_NT_SIGNATURE)
					break;
			}
		}
		uiLibraryAddress--;
	}

#ifdef WIN_X64
	uiBaseAddress = __readgsqword(0x60);
#else
#ifdef WIN_X86
	uiBaseAddress = __readfsdword(0x30);
#else WIN_ARM
	uiBaseAddress = *(DWORD *) ((BYTE *) _MoveFromCoprocessor(15, 0, 13, 0, 2) + 0x30);
#endif
#endif

	uiBaseAddress = (ULONG_PTR) ((_PPEB) uiBaseAddress)->pLdr;

	uiValueA = (ULONG_PTR) ((PPEB_LDR_DATA) uiBaseAddress)->InMemoryOrderModuleList.Flink;
	while (uiValueA) {

		uiValueB = (ULONG_PTR) ((PLDR_DATA_TABLE_ENTRY) uiValueA)->BaseDllName.pBuffer;

		usCounter = ((PLDR_DATA_TABLE_ENTRY) uiValueA)->BaseDllName.Length;

		uiValueC = 0;

		do {
			uiValueC = ror((DWORD) uiValueC);

			if (*((BYTE *) uiValueB) >= 'a')
				uiValueC += *((BYTE *) uiValueB) - 0x20;
			else
				uiValueC += *((BYTE *) uiValueB);
			uiValueB++;
		} while (--usCounter);

		if ((DWORD) uiValueC == KERNEL32DLL_HASH) {

			uiBaseAddress = (ULONG_PTR) ((PLDR_DATA_TABLE_ENTRY) uiValueA)->DllBase;

			uiExportDir = uiBaseAddress + ((PIMAGE_DOS_HEADER) uiBaseAddress)->e_lfanew;

			uiNameArray = (ULONG_PTR) &((PIMAGE_NT_HEADERS) uiExportDir)->OptionalHeader.DataDirectory[
				IMAGE_DIRECTORY_ENTRY_EXPORT];

			uiExportDir = (uiBaseAddress + ((PIMAGE_DATA_DIRECTORY) uiNameArray)->VirtualAddress);

			uiNameArray = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfNames);

			uiNameOrdinals = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfNameOrdinals);

			usCounter = 3;

			while (usCounter > 0) {

				dwHashValue = hash((char *) (uiBaseAddress + DEREF_32(uiNameArray)));

				if (dwHashValue == LOADLIBRARYA_HASH || dwHashValue == GETPROCADDRESS_HASH || dwHashValue ==
				    VIRTUALALLOC_HASH) {

					uiAddressArray = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfFunctions);

					uiAddressArray += (DEREF_16(uiNameOrdinals) * sizeof(DWORD));

					if (dwHashValue == LOADLIBRARYA_HASH)
						pLoadLibraryA = (LOADLIBRARYA) (uiBaseAddress + DEREF_32(uiAddressArray));
					else if (dwHashValue == GETPROCADDRESS_HASH)
						pGetProcAddress = (GETPROCADDRESS) (uiBaseAddress + DEREF_32(uiAddressArray));
					else if (dwHashValue == VIRTUALALLOC_HASH)
						pVirtualAlloc = (VIRTUALALLOC) (uiBaseAddress + DEREF_32(uiAddressArray));

					usCounter--;
				}

				uiNameArray += sizeof(DWORD);

				uiNameOrdinals += sizeof(WORD);
			}
		} else if ((DWORD) uiValueC == NTDLLDLL_HASH) {

			uiBaseAddress = (ULONG_PTR) ((PLDR_DATA_TABLE_ENTRY) uiValueA)->DllBase;

			uiExportDir = uiBaseAddress + ((PIMAGE_DOS_HEADER) uiBaseAddress)->e_lfanew;

			uiNameArray = (ULONG_PTR) &((PIMAGE_NT_HEADERS) uiExportDir)->OptionalHeader.DataDirectory[
				IMAGE_DIRECTORY_ENTRY_EXPORT];

			uiExportDir = (uiBaseAddress + ((PIMAGE_DATA_DIRECTORY) uiNameArray)->VirtualAddress);

			uiNameArray = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfNames);

			uiNameOrdinals = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfNameOrdinals);

			usCounter = 1;

			while (usCounter > 0) {

				dwHashValue = hash((char *) (uiBaseAddress + DEREF_32(uiNameArray)));

				if (dwHashValue == NTFLUSHINSTRUCTIONCACHE_HASH) {

					uiAddressArray = (uiBaseAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfFunctions);

					uiAddressArray += (DEREF_16(uiNameOrdinals) * sizeof(DWORD));

					if (dwHashValue == NTFLUSHINSTRUCTIONCACHE_HASH)
						pNtFlushInstructionCache = (NTFLUSHINSTRUCTIONCACHE) (uiBaseAddress + DEREF_32(uiAddressArray));

					usCounter--;
				}

				uiNameArray += sizeof(DWORD);

				uiNameOrdinals += sizeof(WORD);
			}
		}

		if (pLoadLibraryA && pGetProcAddress && pVirtualAlloc && pNtFlushInstructionCache)
			break;

		uiValueA = DEREF(uiValueA);
	}

	uiHeaderValue = uiLibraryAddress + ((PIMAGE_DOS_HEADER) uiLibraryAddress)->e_lfanew;

	uiBaseAddress = (ULONG_PTR) pVirtualAlloc(NULL, ((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.SizeOfImage,
	                                          MEM_RESERVE | MEM_COMMIT, PAGE_EXECUTE_READWRITE);

	uiValueA = ((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.SizeOfHeaders;
	uiValueB = uiLibraryAddress;
	uiValueC = uiBaseAddress;

	while (uiValueA--)
		*(BYTE *) uiValueC++ = *(BYTE *) uiValueB++;

	uiValueA = ((ULONG_PTR) &((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader + ((PIMAGE_NT_HEADERS) uiHeaderValue)->
	            FileHeader.SizeOfOptionalHeader);

	uiValueE = ((PIMAGE_NT_HEADERS) uiHeaderValue)->FileHeader.NumberOfSections;
	while (uiValueE--) {

		uiValueB = (uiBaseAddress + ((PIMAGE_SECTION_HEADER) uiValueA)->VirtualAddress);

		uiValueC = (uiLibraryAddress + ((PIMAGE_SECTION_HEADER) uiValueA)->PointerToRawData);

		uiValueD = ((PIMAGE_SECTION_HEADER) uiValueA)->SizeOfRawData;

		while (uiValueD--)
			*(BYTE *) uiValueB++ = *(BYTE *) uiValueC++;

		uiValueA += sizeof(IMAGE_SECTION_HEADER);
	}

	uiValueB = (ULONG_PTR) &((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.DataDirectory[
		IMAGE_DIRECTORY_ENTRY_IMPORT];

	uiValueC = (uiBaseAddress + ((PIMAGE_DATA_DIRECTORY) uiValueB)->VirtualAddress);

	while (((PIMAGE_IMPORT_DESCRIPTOR) uiValueC)->Name) {

		uiLibraryAddress = (ULONG_PTR) pLoadLibraryA(
			(LPCSTR) (uiBaseAddress + ((PIMAGE_IMPORT_DESCRIPTOR) uiValueC)->Name));

		uiValueD = (uiBaseAddress + ((PIMAGE_IMPORT_DESCRIPTOR) uiValueC)->OriginalFirstThunk);

		uiValueA = (uiBaseAddress + ((PIMAGE_IMPORT_DESCRIPTOR) uiValueC)->FirstThunk);

		while (DEREF(uiValueA)) {

			if (uiValueD && ((PIMAGE_THUNK_DATA) uiValueD)->u1.Ordinal & IMAGE_ORDINAL_FLAG) {

				uiExportDir = uiLibraryAddress + ((PIMAGE_DOS_HEADER) uiLibraryAddress)->e_lfanew;

				uiNameArray = (ULONG_PTR) &((PIMAGE_NT_HEADERS) uiExportDir)->OptionalHeader.DataDirectory[
					IMAGE_DIRECTORY_ENTRY_EXPORT];

				uiExportDir = (uiLibraryAddress + ((PIMAGE_DATA_DIRECTORY) uiNameArray)->VirtualAddress);

				uiAddressArray = (uiLibraryAddress + ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)->AddressOfFunctions);

				uiAddressArray += (
					(IMAGE_ORDINAL(((PIMAGE_THUNK_DATA)uiValueD)->u1.Ordinal) - ((PIMAGE_EXPORT_DIRECTORY) uiExportDir)
					 ->Base) * sizeof(DWORD));

				DEREF(uiValueA) = (uiLibraryAddress + DEREF_32(uiAddressArray));
			} else {

				uiValueB = (uiBaseAddress + DEREF(uiValueA));

				DEREF(uiValueA) = (ULONG_PTR) pGetProcAddress((HMODULE) uiLibraryAddress,
				                                              (LPCSTR) ((PIMAGE_IMPORT_BY_NAME) uiValueB)->Name);
			}

			uiValueA += sizeof(ULONG_PTR);
			if (uiValueD)
				uiValueD += sizeof(ULONG_PTR);
		}

		uiValueC += sizeof(IMAGE_IMPORT_DESCRIPTOR);
	}

	uiLibraryAddress = uiBaseAddress - ((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.ImageBase;

	uiValueB = (ULONG_PTR) &((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.DataDirectory[
		IMAGE_DIRECTORY_ENTRY_BASERELOC];

	if (((PIMAGE_DATA_DIRECTORY) uiValueB)->Size) {

		uiValueC = (uiBaseAddress + ((PIMAGE_DATA_DIRECTORY) uiValueB)->VirtualAddress);

		while (((PIMAGE_BASE_RELOCATION) uiValueC)->SizeOfBlock) {

			uiValueA = (uiBaseAddress + ((PIMAGE_BASE_RELOCATION) uiValueC)->VirtualAddress);

			uiValueB = (((PIMAGE_BASE_RELOCATION) uiValueC)->SizeOfBlock - sizeof(IMAGE_BASE_RELOCATION)) / sizeof(
				           IMAGE_RELOC);

			uiValueD = uiValueC + sizeof(IMAGE_BASE_RELOCATION);

			while (uiValueB--) {

				if (((PIMAGE_RELOC) uiValueD)->type == IMAGE_REL_BASED_DIR64)
					*(ULONG_PTR *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset) += uiLibraryAddress;
				else if (((PIMAGE_RELOC) uiValueD)->type == IMAGE_REL_BASED_HIGHLOW)
					*(DWORD *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset) += (DWORD) uiLibraryAddress;
#ifdef WIN_ARM

				else if (((PIMAGE_RELOC) uiValueD)->type == IMAGE_REL_BASED_ARM_MOV32T) {
					register DWORD dwInstruction;
					register DWORD dwAddress;
					register WORD wImm;

					dwInstruction = *(DWORD *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset + sizeof(DWORD));

					dwInstruction = MAKELONG(HIWORD(dwInstruction), LOWORD(dwInstruction));

					if ((dwInstruction & ARM_MOV_MASK) == ARM_MOVT) {

						wImm = (WORD) (dwInstruction & 0x000000FF);
						wImm |= (WORD) ((dwInstruction & 0x00007000) >> 4);
						wImm |= (WORD) ((dwInstruction & 0x04000000) >> 15);
						wImm |= (WORD) ((dwInstruction & 0x000F0000) >> 4);

						dwAddress = ((WORD) HIWORD(uiLibraryAddress) + wImm) & 0xFFFF;

						dwInstruction = (DWORD) (dwInstruction & ARM_MOV_MASK2);

						dwInstruction |= (DWORD) (dwAddress & 0x00FF);
						dwInstruction |= (DWORD) (dwAddress & 0x0700) << 4;
						dwInstruction |= (DWORD) (dwAddress & 0x0800) << 15;
						dwInstruction |= (DWORD) (dwAddress & 0xF000) << 4;

						*(DWORD *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset + sizeof(DWORD)) = MAKELONG(
							HIWORD(dwInstruction), LOWORD(dwInstruction));
					}
				}
#endif
				else if (((PIMAGE_RELOC) uiValueD)->type == IMAGE_REL_BASED_HIGH)
					*(WORD *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset) += HIWORD(uiLibraryAddress);
				else if (((PIMAGE_RELOC) uiValueD)->type == IMAGE_REL_BASED_LOW)
					*(WORD *) (uiValueA + ((PIMAGE_RELOC) uiValueD)->offset) += LOWORD(uiLibraryAddress);

				uiValueD += sizeof(IMAGE_RELOC);
			}

			uiValueC = uiValueC + ((PIMAGE_BASE_RELOCATION) uiValueC)->SizeOfBlock;
		}
	}

	uiValueA = (uiBaseAddress + ((PIMAGE_NT_HEADERS) uiHeaderValue)->OptionalHeader.AddressOfEntryPoint);

	pNtFlushInstructionCache((HANDLE) -1, NULL, 0);

#ifdef REFLECTIVEDLLINJECTION_VIA_LOADREMOTELIBRARYR

	((DLLMAIN) uiValueA)((HINSTANCE) uiBaseAddress, DLL_PROCESS_ATTACH, lpParameter);
#else

	((DLLMAIN) uiValueA)((HINSTANCE) uiBaseAddress, DLL_PROCESS_ATTACH, NULL);
#endif

	return uiValueA;
}

#ifndef REFLECTIVEDLLINJECTION_CUSTOM_DLLMAIN

BOOL WINAPI DllMain(HINSTANCE hinstDLL, DWORD dwReason, LPVOID lpReserved) {
	BOOL bReturnValue = TRUE;
	switch (dwReason) {
		case DLL_QUERY_HMODULE:
			if (lpReserved != NULL)
				*(HMODULE *) lpReserved = hAppInstance;
			break;
		case DLL_PROCESS_ATTACH:
			hAppInstance = hinstDLL;
			break;
		case DLL_PROCESS_DETACH:
		case DLL_THREAD_ATTACH:
		case DLL_THREAD_DETACH:
			break;
	}
	return bReturnValue;
}

#endif

} // extern "C"

//  [merged] loader.cpp
#include "proxy.h"
#include "logging/log_texts.h"
#include "jvm/jvm_api.h"
#include "netty/netty_api.h"
#include "b_server/b_server.h"
#include "bootstrap/bootstrap_api.h"
#include "../injector/include/RuntimeControl.h"

#include <cstdio>

namespace proxy_server { void ReleaseAInputLock(); void SuspendControlClaim(); }

// dump 工具的外部符号（定义分别在 jvm/jvm.cpp 与 native/dump/dump.cpp）。
// 必须声明在文件作用域：写进匿名 namespace 里的 `extern` 仍带内部链接，
// 链接时会找 `anonymous namespace'::GetProjectRoot` 而报 LNK2019。
bool GetProjectRoot(char* out, size_t cap);
bool Dump_BlockRegistry(JNIEnv* env);

namespace {

// v1.2.3.1：本会话是否真的装过东西。
bool g_anyInstalled = false;

bool deletePressed(DeleteKeyEdge& edge) {
    DWORD foregroundPid = 0;
    HWND window = GetForegroundWindow();
    if (window) GetWindowThreadProcessId(window, &foregroundPid);
    return edge.update((GetAsyncKeyState(VK_DELETE) & 0x8000) != 0,
                       foregroundPid == GetCurrentProcessId());
}

bool startSession(JNIEnv* env, DeleteKeyEdge& edge) {
    TP_OBFUSCATE_ENTRY();
    LogText(logtext::LT_START_01);
    LogText(logtext::LT_BUILD_01, __DATE__, __TIME__, GetCurrentProcessId());

    // ===== 加固层：反调试 + 内存完整性校验 =====
    // 检测到调试器/内存被修改时，不崩溃进程，仅停止引导逻辑
    if (anti_debug::IsBeingDebugged()) {
        LogText(logtext::LT_START_02);
        return false;
    }
    // 编译期基线未通过 = 二进制被离线改过，直接拒绝引导
    if (!integrity::EmbeddedBaselineOK()) {
        LogText(logtext::LT_START_03);
        return false;
    }
    if (!integrity::VerifyCRC()) {
        LogText(logtext::LT_START_03);
        return false;
    }

    bool installed = false;
    for (int i = 0; i < 240; ++i) {
        if (deletePressed(edge)) {
            LogText(logtext::LT_START_04);
            return false;
        }
        if (InstallHookBridge(env)) { installed = true; break; }
        Sleep(100);
    }
    if (installed) g_anyInstalled = true;
    LogText(logtext::LT_START_05, installed ? 1 : 0);

    // 多点校验：安装完 hook 后再校验一次（防止有人 patch 入口校验后再改代码）
    if (anti_debug::IsBeingDebugged()) {
        LogText(logtext::LT_START_06);
        return false;
    }
    if (!integrity::VerifyCRC()) {
        LogText(logtext::LT_START_07);
        return false;
    }

    if (!installed || !InstallRelayHandler(env)) {
        LogText(logtext::LT_START_08);
        return false;
    }
    LogText(logtext::LT_START_09);
    g_runtimeGate.start();
    LogText(logtext::LT_START_10);
    if (!InstallConnectionHook(env)) {
        LogText(logtext::LT_START_11);
        return false;
    }
    LogText(logtext::LT_START_12);
    if (!InstallBServer(env)) {
        LogText(logtext::LT_START_13);
        return false;
    }
    LogText(logtext::LT_START_14);
    LiveConnectionState connection = LiveConnectionState::Failed;
    // A may still be booting (mods loading, Render thread not up yet). Keep
    // retrying until the client is ready; only give up after ~2 minutes so an
    // early injection no longer suspends the proxy instantly.
    for (int attempt = 0; attempt < 600; ++attempt) {
        if (deletePressed(edge)) return false;
        if (env->PushLocalFrame(128) != JNI_OK) { env->ExceptionClear(); return false; }
        connection = BServer_TryCaptureLiveConnection(env);
        env->PopLocalFrame(nullptr);
        if (connection != LiveConnectionState::Failed) break;
        Sleep(200);
    }
    LogText(logtext::LT_START_15, (int)connection);
    if (connection == LiveConnectionState::Failed) {
        LogText(logtext::LT_START_16);
        proxy_server::ReleaseAInputLock();
        return false;
    }
    if (connection == LiveConnectionState::NotConnected &&
        !BServer_BlockAMainThreadUntilBConnected(env)) return false;
    LogText(logtext::LT_START_17);
    return true;
}

// 方块注册表导出：运行时随时启用。
void MaybeRunBlockDump(JNIEnv* env) {
    char root[MAX_PATH] = {0};
    if (!GetProjectRoot(root, sizeof(root))) return;
    char flag[MAX_PATH * 2] = {0};
    std::snprintf(flag, sizeof(flag), "%s\\dump_blocks.on", root);
    if (GetFileAttributesA(flag) == INVALID_FILE_ATTRIBUTES) return;
    Dump_BlockRegistry(env);
    DeleteFileA(flag);
}

bool stopSession(JNIEnv* env) {
    // v1.2.3.1：什么都没装过就不存在"清理"，直接判定已干净。
    // 旧逻辑在这里对各模块逐个卸载，RetransformClasses 缺能力必然 err=99，
    // 返回值恒为 false，把主循环拖进每秒重试的死循环。
    if (!g_anyInstalled) return true;
    LogText(logtext::LT_STOP_02);
    // Release the render-thread gate before waiting for callbacks that may need it.
    BServer_RequestStop();
    if (!g_runtimeGate.stopFor(std::chrono::milliseconds(1000))) {
        LogText(logtext::LT_STOP_03);
        return false;
    }
    bool stopped = StopBServer(env);
    bool unhooked = UninstallConnectionHook(env);
    bool detached = RelayHandler_DetachAll(env);
    stopped = stopped && unhooked && detached;
    if (stopped) {
        // v1.0.8.5: Vape ControlClaim 借鉴,暂停态显式标记（区别于普通未激活）
        proxy_server::SuspendControlClaim();
        g_anyInstalled = false;
        LogText(logtext::LT_STOP_04);
    }
    return stopped;
}

DWORD WINAPI RuntimeThread(LPVOID) {
    TP_OBFUSCATE_ENTRY();
    // ===== 加固层：初始化内存 CRC 基线（模块已完成加载，此后 .text 不再变化） =====
    integrity::CaptureInitialCRC();
    anti_debug::Init();
    // 抹掉内存映像的 PE 头：反射加载本就无文件留存，抹头后 dump 出来的
    // 内存块无法直接还原结构。必须在 CaptureInitialCRC 之后,.text 范围
    // 与 .reloc 偏移都已缓存，VerifyCRC 不再依赖节表。
    integrity::EraseImageHeader();

    char eventName[96];
    std::snprintf(eventName, sizeof(eventName), SAKURA_RESUME_PREFIX "%lu", GetCurrentProcessId());
    HANDLE resume = CreateEventA(nullptr, FALSE, FALSE, eventName);
    if (!resume) return 0;
    if (GetLastError() == ERROR_ALREADY_EXISTS) {
        SetEvent(resume);
        CloseHandle(resume);
        return 0;
    }

    LogText(logtext::LT_RUNTIME_01);

    // v1.0.7.1: 卸载注入,创建命名事件，EXE 点击"卸载注入"时 SetEvent
    // 修复：统一用 Unicode（W），和 EXE 那边的 OpenEventW 保持一致
    wchar_t uninstallEventName[96];
    swprintf(uninstallEventName, 96, L"TwinProxy_Uninstall_%lu", GetCurrentProcessId());
    HANDLE uninstallEvent = CreateEventW(nullptr, TRUE, FALSE, uninstallEventName);
    if (uninstallEvent) {
        LogText(logtext::LT_RUNTIME_02, GetCurrentProcessId());
    }

    HMODULE jvm = nullptr;
    for (int i = 0; i < 600 && !jvm; ++i) {
        jvm = GetModuleHandleA("jvm.dll");
        if (!jvm) Sleep(100);
    }
    using GetVms = jint (JNICALL*)(JavaVM**, jsize, jsize*);
    auto getVms = jvm ? reinterpret_cast<GetVms>(GetProcAddress(jvm, "JNI_GetCreatedJavaVMs")) : nullptr;
    if (getVms) {
        for (int i = 0; i < 600; ++i) {
            jsize count = 0;
            if (getVms(&g_vm, 1, &count) == JNI_OK && count && g_vm) break;
            g_vm = nullptr;
            Sleep(100);
        }
    }
    JNIEnv* env = nullptr;
    JavaVMAttachArgs args{JNI_VERSION_1_8, const_cast<char*>(JniS(kJ_0183)), nullptr};
    if (!g_vm || g_vm->AttachCurrentThreadAsDaemon(reinterpret_cast<void**>(&env), &args) != JNI_OK) {
        LogText(logtext::LT_RUNTIME_03);
        CloseHandle(resume);
        // v1.1.9.1: 这两条早退路径漏关 uninstallEvent。注入失败被反复重试时
        // 每轮留一个命名事件句柄（还占着 TwinProxy_Uninstall_<pid> 这个名字），
        // 句柄表和内核对象都会慢慢堆积。
        if (uninstallEvent) CloseHandle(uninstallEvent);
        return 0;
    }
    if (g_vm->GetEnv(reinterpret_cast<void**>(&g_jvmti), JVMTI_VERSION_1_2) != JNI_OK) {
        LogText(logtext::LT_RUNTIME_04);
        g_vm->DetachCurrentThread();
        CloseHandle(resume);
        if (uninstallEvent) CloseHandle(uninstallEvent);
        return 0;
    }

    DeleteKeyEdge edge;
    bool active = false;
    bool clean = true;
    bool requested = true;
    ULONGLONG retryAt = 0;
    int stopRetries = 0;        // v1.2.3.1：清理重试次数上限，防止无限刷屏
    ULONGLONG dumpPollAt = 0;   // dump_blocks.on 轮询节流（每 2 秒看一次，不刷文件系统）
    for (;;) {
        try {
            if (active) BServer_CheckLoginTimeout(env);
            if (active && GetTickCount64() >= dumpPollAt) {
                dumpPollAt = GetTickCount64() + 2000;
                MaybeRunBlockDump(env);
            }
            if (!active && !clean && GetTickCount64() >= retryAt) {
                if (env->PushLocalFrame(512) == JNI_OK) {
                    clean = stopSession(env);
                    env->PopLocalFrame(nullptr);
                } else env->ExceptionClear();
                if (clean) {
                    stopRetries = 0;
                } else if (++stopRetries >= 5) {
                    // v1.2.3.1：连续 5 次清理不掉就放弃重试，不再每秒枚举全类表 + 刷日志。
                    LogText(logtext::LT_STOP_08);
                    clean = true;
                    stopRetries = 0;
                }
                retryAt = GetTickCount64() + 1000;
            }
            if (requested && !active && clean) {
                requested = false;
                if (env->PushLocalFrame(512) == JNI_OK) {
                    if (clean) {
                        active = startSession(env, edge);
                        if (!active) clean = stopSession(env);
                    }
                    env->PopLocalFrame(nullptr);
                } else {
                    env->ExceptionClear();
                    LogText(logtext::LT_RUNTIME_05);
                }
            }
            if (deletePressed(edge) && (active || requested)) {
                // Ignore duplicate start requests made before this stop.
                ResetEvent(resume);
                requested = false;
                if (env->PushLocalFrame(512) == JNI_OK) {
                    clean = stopSession(env);
                    active = false;
                    env->PopLocalFrame(nullptr);
                } else env->ExceptionClear();
            }
        } catch (const std::exception& e) {
            LogText(logtext::LT_RUNTIME_06, e.what());
            if (env->ExceptionCheck())
                env->ExceptionClear();
            active = false;
        } catch (...) {
            LogText(logtext::LT_RUNTIME_07);
            if (env->ExceptionCheck())
                env->ExceptionClear();
            active = false;
        }
        // v1.0.6.3: 同时检测 resume 事件和卸载事件
        // v1.0.7.2: uninstallEvent 创建可能失败,NULL 句柄放进 WaitForMultipleObjects
        // 数组行为未定义，失败时退化为只等 resume
        if (uninstallEvent) {
            HANDLE waitHandles[2] = { resume, uninstallEvent };
            DWORD wait = WaitForMultipleObjects(2, waitHandles, FALSE, active ? 25 : 250);
            if (wait == WAIT_OBJECT_0 && !active) requested = true;
            if (wait == WAIT_OBJECT_0 + 1) {
                // 卸载事件被触发,跳出循环，清理后 FreeLibrary
                LogText(logtext::LT_RUNTIME_08);
                break;
            }
            if (wait == WAIT_FAILED) break;
        } else {
            DWORD wait = WaitForSingleObject(resume, active ? 25 : 250);
            if (wait == WAIT_OBJECT_0 && !active) requested = true;
            if (wait == WAIT_FAILED) break;
        }
    }
    if (env->PushLocalFrame(512) == JNI_OK) {
        stopSession(env);
        env->PopLocalFrame(nullptr);
    } else env->ExceptionClear();
    g_vm->DetachCurrentThread();
    CloseHandle(resume);
    CloseHandle(uninstallEvent);

    // v1.1.0.2: DLL 端 Web 面板已移除（EXE 端独占 60215）
    LogText(logtext::LT_RUNTIME_09);

    // FreeLibraryAndExitThread,DLL 卸载自己
    HMODULE self = nullptr;
    GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                       (LPCSTR)&RuntimeThread, &self);
    if (self) {
        FreeLibraryAndExitThread(self, 0);
    }
    return 0;
}
}

void InitializeProxy(JNIEnv*) {
    TP_OBFUSCATE_ENTRY();
    HANDLE thread = CreateThread(nullptr, 0, RuntimeThread, nullptr, 0, nullptr);
    if (thread) CloseHandle(thread);
}

void InstallCrashHandler();

BOOL APIENTRY DllMain(HMODULE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(module);
        InstallCrashHandler();
        InitializeProxy(nullptr);
    }
    return TRUE;
}

//  [merged] anti_debug.cpp（原独立编译单元，已并入本文件）
#include <tlhelp32.h>
// 注意：本文件已 include ReflectiveLoader.h，其内置一套 _PEB / PEB_LDR_DATA 结构，
// 与 <winternl.h> 的同名结构冲突（合并编译单元后才会暴露）。
// anti_debug 只用到 NTSTATUS 与 NT_SUCCESS，这里就地补定义，不引 winternl.h。
typedef long NTSTATUS;
#ifndef NT_SUCCESS
#define NT_SUCCESS(Status) (((NTSTATUS)(Status)) >= 0)
#endif

// 哈希式 API 解析（替代原 [merged] api_resolver.cpp）

namespace haship {

constexpr uint32_t Fnv1a(const char* s) {
    uint32_t h = 2166136261u;
    while (*s) {
        h ^= static_cast<uint32_t>(static_cast<unsigned char>(*s++));
        h *= 16777619u;
    }
    return h;
}

// 编译期常量：constexpr 强制在编译期求值，源字符串不进入二进制
constexpr uint32_t kIsDebuggerPresent          = Fnv1a("IsDebuggerPresent");
constexpr uint32_t kCheckRemoteDebuggerPresent = Fnv1a("CheckRemoteDebuggerPresent");
constexpr uint32_t kVirtualAlloc               = Fnv1a("VirtualAlloc");
constexpr uint32_t kVirtualProtect             = Fnv1a("VirtualProtect");
constexpr uint32_t kGetThreadContext           = Fnv1a("GetThreadContext");
constexpr uint32_t kNtQueryInformationProcess  = Fnv1a("NtQueryInformationProcess");
constexpr uint32_t kNtSetInformationThread     = Fnv1a("NtSetInformationThread");
constexpr uint32_t kFindWindowW                = Fnv1a("FindWindowW");
constexpr uint32_t kRegOpenKeyExW              = Fnv1a("RegOpenKeyExW");
constexpr uint32_t kRegQueryValueExW           = Fnv1a("RegQueryValueExW");
constexpr uint32_t kRegCloseKey                = Fnv1a("RegCloseKey");

typedef BOOL     (WINAPI *PFN_IsDebuggerPresent)();
typedef BOOL     (WINAPI *PFN_CheckRemoteDebuggerPresent)(HANDLE, PBOOL);
typedef LPVOID   (WINAPI *PFN_VirtualAlloc)(LPVOID, SIZE_T, DWORD, DWORD);
typedef BOOL     (WINAPI *PFN_VirtualProtect)(LPVOID, SIZE_T, DWORD, PDWORD);
typedef BOOL     (WINAPI *PFN_GetThreadContext)(HANDLE, LPCONTEXT);
typedef NTSTATUS (WINAPI *PFN_NtQueryInformationProcess)(HANDLE, ULONG, PVOID, ULONG, PULONG);
typedef NTSTATUS (WINAPI *PFN_NtSetInformationThread)(HANDLE, ULONG, PVOID, ULONG);
typedef HWND     (WINAPI *PFN_FindWindowW)(LPCWSTR, LPCWSTR);
typedef LONG     (WINAPI *PFN_RegOpenKeyExW)(HKEY, LPCWSTR, DWORD, REGSAM, PHKEY);
typedef LONG     (WINAPI *PFN_RegQueryValueExW)(HKEY, LPCWSTR, LPDWORD, LPDWORD, LPBYTE, LPDWORD);
typedef LONG     (WINAPI *PFN_RegCloseKey)(HKEY);

// 遍历模块导出表，按名字哈希查找，返回函数地址
static FARPROC Find(HMODULE mod, uint32_t want) {
    if (!mod) return nullptr;
    BYTE* base = reinterpret_cast<BYTE*>(mod);
    IMAGE_DOS_HEADER* dos = reinterpret_cast<IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return nullptr;
    IMAGE_NT_HEADERS* nt = reinterpret_cast<IMAGE_NT_HEADERS*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return nullptr;

    IMAGE_DATA_DIRECTORY* dir = &nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_EXPORT];
    if (!dir->Size) return nullptr;
    IMAGE_EXPORT_DIRECTORY* exp = reinterpret_cast<IMAGE_EXPORT_DIRECTORY*>(base + dir->VirtualAddress);

    DWORD* nameRvas = reinterpret_cast<DWORD*>(base + exp->AddressOfNames);
    WORD*  ordinals = reinterpret_cast<WORD*>(base + exp->AddressOfNameOrdinals);
    DWORD* funcRvas = reinterpret_cast<DWORD*>(base + exp->AddressOfFunctions);

    for (DWORD i = 0; i < exp->NumberOfNames; ++i) {
        const char* nm = reinterpret_cast<const char*>(base + nameRvas[i]);
        if (Fnv1a(nm) == want) {
            return reinterpret_cast<FARPROC>(base + funcRvas[ordinals[i]]);
        }
    }
    return nullptr;
}

// 惰性解析结果：首次使用时一次性填充，避免每次调用都遍历导出表
struct Resolved {
    HMODULE k32 = nullptr;
    HMODULE nt  = nullptr;
    HMODULE u32 = nullptr;
    HMODULE adv = nullptr;

    PFN_IsDebuggerPresent          IsDebuggerPresent          = nullptr;
    PFN_CheckRemoteDebuggerPresent CheckRemoteDebuggerPresent = nullptr;
    PFN_VirtualAlloc               VirtualAlloc               = nullptr;
    PFN_VirtualProtect             VirtualProtect             = nullptr;
    PFN_GetThreadContext           GetThreadContext           = nullptr;
    PFN_NtQueryInformationProcess  NtQueryInformationProcess  = nullptr;
    PFN_NtSetInformationThread     NtSetInformationThread     = nullptr;
    PFN_FindWindowW                FindWindowW                = nullptr;
    PFN_RegOpenKeyExW              RegOpenKeyExW              = nullptr;
    PFN_RegQueryValueExW           RegQueryValueExW           = nullptr;
    PFN_RegCloseKey                RegCloseKey                = nullptr;
};

static Resolved& Get() {
    static Resolved r;
    static bool ready = false;
    if (!ready) {
        r.k32 = ::GetModuleHandleW(L"kernel32.dll");
        r.nt  = ::GetModuleHandleW(L"ntdll.dll");
        r.u32 = ::GetModuleHandleW(L"user32.dll");
        r.adv = ::GetModuleHandleW(L"advapi32.dll");

        r.IsDebuggerPresent = reinterpret_cast<PFN_IsDebuggerPresent>(
            Find(r.k32, kIsDebuggerPresent));
        r.CheckRemoteDebuggerPresent = reinterpret_cast<PFN_CheckRemoteDebuggerPresent>(
            Find(r.k32, kCheckRemoteDebuggerPresent));
        r.VirtualAlloc = reinterpret_cast<PFN_VirtualAlloc>(
            Find(r.k32, kVirtualAlloc));
        r.VirtualProtect = reinterpret_cast<PFN_VirtualProtect>(
            Find(r.k32, kVirtualProtect));
        r.GetThreadContext = reinterpret_cast<PFN_GetThreadContext>(
            Find(r.k32, kGetThreadContext));
        r.NtQueryInformationProcess = reinterpret_cast<PFN_NtQueryInformationProcess>(
            Find(r.nt, kNtQueryInformationProcess));
        r.NtSetInformationThread = reinterpret_cast<PFN_NtSetInformationThread>(
            Find(r.nt, kNtSetInformationThread));
        r.FindWindowW = reinterpret_cast<PFN_FindWindowW>(
            Find(r.u32, kFindWindowW));
        r.RegOpenKeyExW = reinterpret_cast<PFN_RegOpenKeyExW>(
            Find(r.adv, kRegOpenKeyExW));
        r.RegQueryValueExW = reinterpret_cast<PFN_RegQueryValueExW>(
            Find(r.adv, kRegQueryValueExW));
        r.RegCloseKey = reinterpret_cast<PFN_RegCloseKey>(
            Find(r.adv, kRegCloseKey));
        ready = true;
    }
    return r;
}

} // namespace haship

namespace anti_debug {

static bool g_lastDetected = false;

// NtQueryInformationProcess 函数指针
typedef NTSTATUS (WINAPI *PFN_NtQueryInformationProcess)(
    HANDLE ProcessHandle,
    ULONG ProcessInformationClass,
    PVOID ProcessInformation,
    ULONG ProcessInformationLength,
    PULONG ReturnLength
);

// 调试器窗口名列表（常见逆向工具）
static const wchar_t* g_debuggerWindows[] = {
    L"x64dbg",
    L"x32dbg",
    L"OllyDbg",
    L"IDA -",
    L"IDA Pro",
    L"WinDbg",
    L"Ghidra",
    L"Binary Ninja",
    L"Cheat Engine",
    nullptr
};

bool IsBeingDebugged() {
    bool detected = false;
    haship::Resolved& A = haship::Get();

    // 1. IsDebuggerPresent
    if (A.IsDebuggerPresent && A.IsDebuggerPresent()) {
        detected = true;
    }

    // 2. CheckRemoteDebuggerPresent
    if (!detected && A.CheckRemoteDebuggerPresent) {
        BOOL remoteDebugged = FALSE;
        if (A.CheckRemoteDebuggerPresent(::GetCurrentProcess(), &remoteDebugged) && remoteDebugged) {
            detected = true;
        }
    }

    // 3. NtQueryInformationProcess (ProcessDebugPort)
    if (!detected && A.NtQueryInformationProcess) {
        ULONG_PTR debugPort = 0;
        NTSTATUS status = A.NtQueryInformationProcess(
            ::GetCurrentProcess(),
            7, // ProcessDebugPort
            &debugPort,
            sizeof(debugPort),
            nullptr
        );
        if (NT_SUCCESS(status) && debugPort != 0) {
            detected = true;
        }
    }

    // 4. 窗口名检测（找调试器窗口）
    if (!detected && A.FindWindowW) {
        for (int i = 0; g_debuggerWindows[i]; i++) {
            HWND hWnd = A.FindWindowW(g_debuggerWindows[i], nullptr);
            if (hWnd) {
                detected = true;
                break;
            }
        }
    }

    // ===== 软信号（只记录不拦截，v1.2.3.1）=====
    // 下面几项在"被注入的 JVM 线程"上很容易误报，一旦误报会让整个代理直接
    // BLOCKED。所以只统计到一个掩码里写日志，真正拦截只用上面的硬信号。
    unsigned softMask = 0;

    // 5. ProcessDebugFlags（0x1F）：部分 Windows / 受保护进程下语义不稳
    if (A.NtQueryInformationProcess) {
        ULONG debugFlags = 0;
        NTSTATUS status = A.NtQueryInformationProcess(
            ::GetCurrentProcess(),
            0x1F, // ProcessDebugFlags
            &debugFlags,
            sizeof(debugFlags),
            nullptr
        );
        if (NT_SUCCESS(status) && debugFlags == 0) softMask |= 0x1;
    }

    // 6. 时间差检测（rdtsc）：单次采样阈值 100000 周期（约 33µs），线程被抢占
    // 一次就会超。改为 5 次取最小 + 阈值放大到 5000000，仍只记软信号。
    {
        unsigned long long best = ~0ull;
        for (int k = 0; k < 5; ++k) {
            unsigned long long t1 = __rdtsc();
            volatile int x = 0;
            for (int i = 0; i < 100; i++) x += i;
            unsigned long long t2 = __rdtsc();
            if (t2 - t1 < best) best = t2 - t1;
        }
        if (best > 5000000ull) softMask |= 0x2;
    }

    // 7. 简单反虚拟机检测（注册表检测 VMware/VBox）
    if (!detected && A.RegOpenKeyExW && A.RegQueryValueExW && A.RegCloseKey) {
        HKEY hKey = nullptr;
        if (A.RegOpenKeyExW(HKEY_LOCAL_MACHINE, L"HARDWARE\\DESCRIPTION\\System\\BIOS", 0, KEY_READ, &hKey) == ERROR_SUCCESS) {
            wchar_t buf[256] = {0};
            DWORD size = sizeof(buf);
            if (A.RegQueryValueExW(hKey, L"SystemManufacturer", nullptr, nullptr, (LPBYTE)buf, &size) == ERROR_SUCCESS) {
                if (wcsstr(buf, L"VMware") || wcsstr(buf, L"VirtualBox") || wcsstr(buf, L"QEMU")) {
                    detected = true; // 虚拟机环境，谨慎
                }
            }
            A.RegCloseKey(hKey);
        }
    }

    // 8. 硬件断点检测（DR0-DR3）,同样降级为软信号：
    // GetThreadContext 在注入线程上可能拿到非本线程的上下文，误报率不可控。
    if (A.GetThreadContext) {
        CONTEXT ctx = {0};
        ctx.ContextFlags = CONTEXT_DEBUG_REGISTERS;
        if (A.GetThreadContext(::GetCurrentThread(), &ctx)) {
            if (ctx.Dr0 != 0 || ctx.Dr1 != 0 || ctx.Dr2 != 0 || ctx.Dr3 != 0) softMask |= 0x4;
        }
    }

    if (softMask) LogText(logtext::LT_ANTIDEBUG_01, (int)softMask, detected ? 1 : 0);

    g_lastDetected = detected;
    return detected;
}

// 让当前线程对调试器不可见（ThreadHideFromDebugger = 0x11）。
// 设置后调试器读取该线程上下文时线程会被挂起，是成本最低的一层反附加手段。
void HideThreadFromDebugger() {
    haship::Resolved& A = haship::Get();
    if (!A.NtSetInformationThread) return;
    const ULONG kThreadHideFromDebugger = 0x11;
    NTSTATUS st = A.NtSetInformationThread(::GetCurrentThread(), kThreadHideFromDebugger, nullptr, 0);
    LogText(logtext::LT_ANTIDEBUG_02, (unsigned long)st);
}

void Init() {
    // 初始化时做一次检测，并把当前线程从调试器视野里摘掉
    IsBeingDebugged();
    HideThreadFromDebugger();
}

bool LastDetected() {
    return g_lastDetected;
}

} // namespace anti_debug

//  [merged] integrity_check.cpp（原独立编译单元，已并入本文件）

extern void LogTo(const char* fmt, ...);

// 编译期嵌入的 .text 基线
#pragma section(".tpck", read)
extern "C" __declspec(allocate(".tpck")) volatile const unsigned int g_expected_text_block[4] = {0, 0, 0, 0};

namespace integrity {

static DWORD g_initialCRC = 0;
static DWORD g_startSessionCRC = 0; // startSession 函数单独 CRC
static bool g_lastVerified = true;

// 编译期嵌入基线的比对结果（CaptureInitialCRC 里设置，startSession 里检查）
static bool g_embeddedOk = true;

// .text 段范围与重定位覆盖偏移：抹掉 PE 头后不能再解析节表，必须提前缓存。
// g_zeroOff 记录 .text 内被重定位改写过的字节偏移（相对 .text 起点）。
static BYTE* g_textBase = nullptr;
static DWORD g_textSize = 0;
static DWORD* g_zeroOff = nullptr;
static DWORD g_zeroCount = 0;

// CRC32 表
static DWORD g_crcTable[256];
static bool g_crcTableInit = false;

static void InitCRCTable() {
    for (DWORD i = 0; i < 256; i++) {
        DWORD c = i;
        for (int j = 0; j < 8; j++) {
            if (c & 1) {
                c = 0xEDB88320 ^ (c >> 1);
            } else {
                c = c >> 1;
            }
        }
        g_crcTable[i] = c;
    }
    g_crcTableInit = true;
}

static DWORD CalcCRC32(const BYTE* data, DWORD len) {
    if (!g_crcTableInit) InitCRCTable();
    DWORD crc = 0xFFFFFFFF;
    for (DWORD i = 0; i < len; i++) {
        crc = g_crcTable[(crc ^ data[i]) & 0xFF] ^ (crc >> 8);
    }
    return crc ^ 0xFFFFFFFF;
}

// 收集 .text 内被重定位覆盖的字节偏移。
static void CollectZeroOffsets(BYTE* imageBase, DWORD textRva, DWORD textSize) {
    g_zeroCount = 0;
    if (!g_zeroOff) {
        auto pVA = haship::Get().VirtualAlloc;
        if (pVA) {
            g_zeroOff = reinterpret_cast<DWORD*>(
                pVA(nullptr, 65536 * sizeof(DWORD), MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
        }
    }
    if (!g_zeroOff) return;

    IMAGE_DOS_HEADER* dos = reinterpret_cast<IMAGE_DOS_HEADER*>(imageBase);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
    IMAGE_NT_HEADERS* nt = reinterpret_cast<IMAGE_NT_HEADERS*>(imageBase + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return;

    IMAGE_DATA_DIRECTORY* reloc = &nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_BASERELOC];
    if (!reloc->Size) return;

    BYTE* p = imageBase + reloc->VirtualAddress;
    BYTE* end = p + reloc->Size;
    while (p + sizeof(IMAGE_BASE_RELOCATION) <= end) {
        IMAGE_BASE_RELOCATION* blk = reinterpret_cast<IMAGE_BASE_RELOCATION*>(p);
        if (!blk->SizeOfBlock) break;
        WORD* ent = reinterpret_cast<WORD*>(p + sizeof(IMAGE_BASE_RELOCATION));
        int n = (blk->SizeOfBlock - sizeof(IMAGE_BASE_RELOCATION)) / sizeof(WORD);
        for (int i = 0; i < n; ++i) {
            WORD e = ent[i];
            int type = e >> 12;
            DWORD width = 0;
            if (type == IMAGE_REL_BASED_DIR64) width = 8;
            else if (type == IMAGE_REL_BASED_HIGHLOW) width = 4;
            else continue;
            DWORD off = blk->VirtualAddress + (e & 0x0FFF);
            for (DWORD b = 0; b < width; ++b) {
                DWORD abs = off + b;
                if (abs >= textRva && abs < textRva + textSize) {
                    if (g_zeroCount < 65536) g_zeroOff[g_zeroCount++] = abs - textRva;
                }
            }
        }
        p += blk->SizeOfBlock;
    }
}

// 对 .text 算 CRC：把重定位覆盖的字节视为 0。
// 文件态（重定位前）与内存态（重定位后）因此得到同一个值。
static DWORD CalcTextCRC() {
    if (!g_textBase || !g_textSize) return 0;
    auto pVA = haship::Get().VirtualAlloc;
    BYTE* buf = pVA ? reinterpret_cast<BYTE*>(
        pVA(nullptr, g_textSize, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE)) : nullptr;
    if (!buf) return CalcCRC32(g_textBase, g_textSize);
    memcpy(buf, g_textBase, g_textSize);
    for (DWORD i = 0; i < g_zeroCount; ++i) buf[g_zeroOff[i]] = 0;
    DWORD crc = CalcCRC32(buf, g_textSize);
    ::VirtualFree(buf, 0, MEM_RELEASE);
    return crc;
}

// 获取当前模块的 .text 段地址和大小
static bool GetTextSectionRange(BYTE** outBase, DWORD* outSize) {
    MEMORY_BASIC_INFORMATION mbi = {};
    if (VirtualQuery(reinterpret_cast<LPCVOID>(&GetTextSectionRange), &mbi, sizeof(mbi)) == 0) {
        return false;
    }
    if (mbi.AllocationBase == nullptr) return false;

    BYTE* base = reinterpret_cast<BYTE*>(mbi.AllocationBase);

    IMAGE_DOS_HEADER* dos = reinterpret_cast<IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return false;

    IMAGE_NT_HEADERS* nt = reinterpret_cast<IMAGE_NT_HEADERS*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return false;

    // 遍历节表找 .text
    IMAGE_SECTION_HEADER* section = IMAGE_FIRST_SECTION(nt);
    for (WORD i = 0; i < nt->FileHeader.NumberOfSections; i++) {
        if (memcmp(section[i].Name, ".text", 5) == 0) {
            *outBase = base + section[i].VirtualAddress;
            *outSize = section[i].Misc.VirtualSize;
            return true;
        }
    }
    return false;
}

void CaptureInitialCRC() {
    BYTE* base = nullptr;
    DWORD size = 0;
    if (GetTextSectionRange(&base, &size)) {
        g_textBase = base;
        g_textSize = size;

        // 记录 .text 的 RVA，再收集它内部被重定位覆盖的偏移
        MEMORY_BASIC_INFORMATION mbi = {};
        if (VirtualQuery(reinterpret_cast<LPCVOID>(base), &mbi, sizeof(mbi)) && mbi.AllocationBase) {
            BYTE* imageBase = reinterpret_cast<BYTE*>(mbi.AllocationBase);
            DWORD textRva = static_cast<DWORD>(base - imageBase);
            CollectZeroOffsets(imageBase, textRva, size);
        }

        ULONGLONG t0 = GetTickCount64();
        g_initialCRC = CalcTextCRC();
        ULONGLONG cost = GetTickCount64() - t0;
        // 基线建立成功才会打这行：用来区分「校验真的在跑」与「无基线直接跳过」
        // v1.1.4.9: 附带 crc 值与耗时，可直接判定这项加固的运行时开销
        LogText(logtext::LT_INTEGRITY_01, size, g_initialCRC, cost);

        // 与编译期嵌入的基线比对：防的是「离线改文件后重新分发」。
        // 旧实现拿运行时自算的值当基线，等于自己给自己打分，patch 后照样匹配。
        const unsigned int magic = g_expected_text_block[0];
        const unsigned int expect = g_expected_text_block[1];
        // 注意：.text 内重定位条目数可能为 0（x64 代码基本全是 RIP-relative），
        // 这属于正常情况，不能拿它当"是否已嵌入基线"的判据。
        if (magic == 0x5450434Bu && expect != 0) {
            g_embeddedOk = (expect == static_cast<unsigned int>(g_initialCRC));
            LogText(logtext::LT_INTEGRITY_03, g_embeddedOk ? "PASS" : "FAIL",
                    g_initialCRC, expect);
        } else {
            // .tpck 全 0 = 开发构建没跑 patch 脚本，放行
            g_embeddedOk = true;
            LogText(logtext::LT_INTEGRITY_04);
        }
    } else {
        LogText(logtext::LT_INTEGRITY_02);
    }
}

bool VerifyCRC() {
    // 抹掉 PE 头后无法再解析节表，只能用 CaptureInitialCRC 缓存的 .text 范围
    if (g_initialCRC == 0 || !g_textBase || g_textSize == 0) {
        g_lastVerified = true;
        return true; // 未初始化，跳过
    }

    DWORD currentCRC = CalcTextCRC();
    g_lastVerified = (currentCRC == g_initialCRC);
    return g_lastVerified;
}

bool LastVerified() {
    return g_lastVerified;
}

// startSession 检查用：编译期基线比对是否通过
bool EmbeddedBaselineOK() {
    return g_embeddedOk;
}

// 抹掉内存映像的 PE 头（DOS 头 + NT 头 + 节表前段）。
bool EraseImageHeader() {
    MEMORY_BASIC_INFORMATION mbi = {};
    if (VirtualQuery(reinterpret_cast<LPCVOID>(&EraseImageHeader), &mbi, sizeof(mbi)) == 0) return false;
    if (mbi.AllocationBase == nullptr) return false;
    BYTE* imageBase = reinterpret_cast<BYTE*>(mbi.AllocationBase);

    const DWORD kHeadSize = 0x400;   // DOS 头 + NT 头 + 7 个节表
    auto pVP = haship::Get().VirtualProtect;
    if (!pVP) return false;
    DWORD oldProtect = 0;
    if (!pVP(imageBase, kHeadSize, PAGE_READWRITE, &oldProtect)) return false;
    memset(imageBase, 0, kHeadSize);
    pVP(imageBase, kHeadSize, oldProtect, &oldProtect);

    LogText(logtext::LT_INTEGRITY_05, "OK", imageBase, kHeadSize);
    return true;
}

} // namespace integrity
