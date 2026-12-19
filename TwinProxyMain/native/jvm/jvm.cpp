#include "proxy.h"
#include "../jni/jni_strings.h"
#include "logging/log_texts.h"

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <shlobj.h>
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "ole32.lib")

JavaVM*   g_vm    = nullptr;
jvmtiEnv* g_jvmti = nullptr;

// v1.1.1.3: 真实用户 Roaming,API 直取，不信任 APPDATA 环境变量（登录器可能重定向）。
bool GetRealRoamingAppData(char* out, size_t cap) {
    if (!out || cap == 0) return false;
    PWSTR path = nullptr;
    HRESULT hr = SHGetKnownFolderPath(FOLDERID_RoamingAppData, 0, nullptr, &path);
    if (FAILED(hr) || !path) return false;
    int n = WideCharToMultiByte(CP_UTF8, 0, path, -1, out, (int)cap, nullptr, nullptr);
    CoTaskMemFree(path);
    return n > 0;
}

void Dbg(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    MessageBoxA(nullptr, buf, "TwinProxy", MB_OK);
    LogText(logtext::LT_DUMP_09, buf);
}

// v1.0.8.2: 读取注入器写入的 %APPDATA%\TwinProxy\paths.ini 的 project_root。
// v1.1.1.3: 定位改为真实用户 Roaming（API 直取），固定读
// C:\Users\<user>\AppData\Roaming\TwinProxy\paths.ini，不受登录器重定向 APPDATA 影响。
bool GetProjectRoot(char* out, size_t cap) {
    char roaming[MAX_PATH];
    if (!GetRealRoamingAppData(roaming, sizeof(roaming))) return false;
    char ini[MAX_PATH];
    // v1.2.8.8: roaming 最长可到 MAX_PATH-1，再拼 20 字节后缀会写穿栈缓冲。
    // 换成有界格式化，放不下就当路径不存在处理。
    if (_snprintf_s(ini, sizeof(ini), _TRUNCATE, "%s\\TwinProxy\\paths.ini", roaming) < 0) return false;
    HANDLE f = CreateFileA(ini, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (f == INVALID_HANDLE_VALUE) return false;
    char buf[1024] = { 0 };
    DWORD rd = 0;
    if (!ReadFile(f, buf, sizeof(buf) - 1, &rd, NULL)) {
        CloseHandle(f);
        return false;
    }
    CloseHandle(f);
    const char* line = strstr(buf, "project_root=");
    if (!line) return false;
    line += strlen("project_root=");
    const char* end = strchr(line, '\r');
    if (!end) end = strchr(line, '\n');
    if (!end) end = line + strlen(line);
    size_t len = (size_t)(end - line);
    while (len > 0 && (line[len - 1] == '\r' || line[len - 1] == '\n' || line[len - 1] == ' ')) len--;
    if (len == 0 || len >= cap) return false;
    memcpy(out, line, len);
    out[len] = 0;
    return true;
}

// LogToV 实现已移至 log_texts.cpp（日志文案中心统一输出）
// LogTo：保持既有调用方式（fmt, ...），内部转发到 LogToV
void LogTo(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    LogToV(fmt, ap);
    va_end(ap);
}

void LogAndClearException(JNIEnv* env, const char* where) {
    if (!env || !env->ExceptionCheck()) return;
    jthrowable t = env->ExceptionOccurred();
    env->ExceptionClear();

    jclass thrCls = env->FindClass("java/lang/Throwable");
    jmethodID toStringMid =
        env->GetMethodID(thrCls, JniS(kJ_0127), JniS(kJ_0055));
    jstring msg = (jstring)env->CallObjectMethod(t, toStringMid);

    const char* c = msg ? env->GetStringUTFChars(msg, nullptr) : "<unknown>";
    // v1.0.8.6: 原为 Dbg()（MessageBoxA 阻塞弹窗）。LogAndClearException 常在
    LogText(logtext::LT_DUMP_10, where, c);
    if (msg) env->ReleaseStringUTFChars(msg, c);

    jmethodID pst = env->GetMethodID(thrCls, JniS(kJ_0193), JniS(kJ_0011));
    if (pst) env->CallVoidMethod(t, pst);
    if (env->ExceptionCheck()) env->ExceptionClear();

    env->DeleteLocalRef(t);
    env->DeleteLocalRef(thrCls);
    if (msg) env->DeleteLocalRef(msg);
}

JniAttach::JniAttach() {
    if (!g_vm) return;
    jint rc = g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8);
    if (rc == JNI_EDETACHED) {
        JavaVMAttachArgs args{};
        args.version = JNI_VERSION_1_8;
        args.name = const_cast<char*>(JniS(kJ_0202));
        args.group = nullptr;
        if (g_vm->AttachCurrentThreadAsDaemon(
                reinterpret_cast<void**>(&env), &args) == JNI_OK) {
            attached = true;
        } else {
            env = nullptr;
        }
    } else if (rc != JNI_OK) {
        env = nullptr;
    }
}

JniAttach::~JniAttach() {
    if (attached && g_vm) g_vm->DetachCurrentThread();
}

jobject GetMinecraftClassLoader(JNIEnv* env, jvmtiEnv* jvmti) {
    if (!env || !jvmti) return nullptr;

    jint count = 0;
    jthread* threads = nullptr;
    if (jvmti->GetAllThreads(&count, &threads) != JVMTI_ERROR_NONE) {
        return nullptr;
    }

    static int s_dump_count = 0;
    bool dump = (s_dump_count++ < 3);
    if (dump) LogText(logtext::LT_GETMINECRAFTCLASSLOADER_01, (int)count);

    jobject result = nullptr;
    // 遍历所有线程：GetThreadInfo 返回的 context_class_loader 与 GetAllThreads
    // 返回的 jthread 都是 JNI 局部引用，必须逐个 DeleteLocalRef，否则局部
    // 引用表在 64 槽容量的 JVM 上直接溢出 -> javaw 崩溃（msvcp140 0xc0000005）。
    for (jint i = 0; i < count; ++i) {
        jvmtiThreadInfo info{};
        if (jvmti->GetThreadInfo(threads[i], &info) != JVMTI_ERROR_NONE) {
            env->DeleteLocalRef(threads[i]);
            continue;
        }

        bool hasLoader = (info.context_class_loader != nullptr);
        if (dump) {
            LogText(logtext::LT_THREAD_01,
                  (int)i,
                  info.name ? info.name : "(null)",
                  hasLoader ? 1 : 0);
        }

        bool hit = info.name && hasLoader &&
                   std::strcmp(info.name, "Render thread") == 0;

        if (!hit && info.name && hasLoader) {
            jclass conn = LoadClassInLoader(env, info.context_class_loader,
                                            "net.minecraft.network.Connection");
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (conn) {
                if (dump) LogText(logtext::LT_MSG_02);
                hit = true;
                env->DeleteLocalRef(conn);
            }
        }

        if (hit && !result)
            result = env->NewGlobalRef(info.context_class_loader);

        if (info.name) jvmti->Deallocate(reinterpret_cast<unsigned char*>(info.name));
        if (hasLoader && info.context_class_loader)
            env->DeleteLocalRef(info.context_class_loader);
        env->DeleteLocalRef(threads[i]);
    }

    jvmti->Deallocate(reinterpret_cast<unsigned char*>(threads));
    return result;
}

jclass LoadClassInLoader(JNIEnv* env, jobject classLoader, const char* dotName) {
    if (!env || !classLoader || !dotName) return nullptr;

    jclass clCls = env->GetObjectClass(classLoader);
    jmethodID mid =
        env->GetMethodID(clCls, JniS(kJ_0194), JniS(kJ_0195));
    if (!mid) {
        env->ExceptionClear();
        env->DeleteLocalRef(clCls);
        return nullptr;
    }

    jstring jname = env->NewStringUTF(dotName);
    jclass  result = (jclass)env->CallObjectMethod(classLoader, mid, jname);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        result = nullptr;
    }

    env->DeleteLocalRef(jname);
    env->DeleteLocalRef(clCls);
    return result;
}

// SEH crash recorder: installs a top-level filter that logs the exception
static void LogCrashLine(const char* fmt, ...) {
    char msg[1024];
    va_list ap;
    va_start(ap, fmt);
    SYSTEMTIME st;
    GetLocalTime(&st);
    int base = snprintf(msg, sizeof(msg),
                        "[%04d-%02d-%02d %02d:%02d:%02d.%03d] ",
                        st.wYear, st.wMonth, st.wDay,
                        st.wHour, st.wMinute, st.wSecond, st.wMilliseconds);
    vsnprintf(msg + base, sizeof(msg) - base, fmt, ap);
    va_end(ap);

    char buf[MAX_PATH];
    char root[MAX_PATH] = {0};
    char tmpDir[MAX_PATH] = {0};
    if (GetTempPathA(MAX_PATH, tmpDir) == 0) lstrcpynA(tmpDir, ".\\", MAX_PATH);
    _snprintf_s(buf, sizeof(buf), _TRUNCATE, "%sTwinProxy-crash.log", tmpDir);
    const char* path = buf;
    if (GetProjectRoot(root, sizeof(root))) {
        // v1.2.8.8: root 可占满 MAX_PATH-1，拼 15 字节后缀会溢出。截断就退回临时目录。
        if (_snprintf_s(buf, sizeof(buf), _TRUNCATE, "%s\\logs\\crash.log", root) >= 0) path = buf;
    }
    HANDLE f = CreateFileA(path, FILE_APPEND_DATA,
                           FILE_SHARE_READ | FILE_SHARE_WRITE,
                           NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (f == INVALID_HANDLE_VALUE)
        return;
    DWORD wrote = 0;
    WriteFile(f, msg, (DWORD)strlen(msg), &wrote, NULL);
    CloseHandle(f);
}

static LONG WINAPI CrashHandler(EXCEPTION_POINTERS* ep) {
    if (!ep || !ep->ExceptionRecord)
        return EXCEPTION_CONTINUE_SEARCH;
#ifdef _MSC_VER
    __try {
#endif
        DWORD code = ep->ExceptionRecord->ExceptionCode;
        void* addr = ep->ExceptionRecord->ExceptionAddress;
        LogCrashLine("CRASH: code=0x%08lx addr=%p", code, addr);

        HMODULE mod = nullptr;
        if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                                   GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                               (LPCSTR)addr, &mod)) {
            char name[MAX_PATH];
            if (GetModuleFileNameA(mod, name, MAX_PATH) > 0) {
                char* slash = strrchr(name, '\\');
                LogCrashLine("CRASH: module=%s base=%p offset=0x%llx",
                      slash ? slash + 1 : name, (void*)mod,
                      (unsigned long long)((char*)addr - (char*)mod));
            }
        }

        // MSVC C++ exceptions (0xe06d7363) carry the thrown object and its
        // RTTI type descriptor in ExceptionInformation[1] and [2].
        if (code == 0xe06d7363 && ep->ExceptionRecord->NumberParameters >= 3) {
            LogCrashLine("CRASH: e06d7363 typeinfo=%p object=%p",
                  (void*)ep->ExceptionRecord->ExceptionInformation[2],
                  (void*)ep->ExceptionRecord->ExceptionInformation[1]);
        }
#ifdef _MSC_VER
    } __except (EXCEPTION_EXECUTE_HANDLER) {}
#endif
    return EXCEPTION_CONTINUE_SEARCH;
}

void InstallCrashHandler() {
    SetUnhandledExceptionFilter(CrashHandler);
}

// classfile.cpp
#include "jvm/jvm_api.h"

#include <stdexcept>

void ClassBuilder::be16(std::vector<u1>& out, u2 v) {
    out.push_back(static_cast<u1>(v >> 8));
    out.push_back(static_cast<u1>(v & 0xFF));
}

void ClassBuilder::be32(std::vector<u1>& out, u4 v) {
    out.push_back(static_cast<u1>((v >> 24) & 0xFF));
    out.push_back(static_cast<u1>((v >> 16) & 0xFF));
    out.push_back(static_cast<u1>((v >>  8) & 0xFF));
    out.push_back(static_cast<u1>( v        & 0xFF));
}

ClassBuilder::ClassBuilder(std::string thisInternal,
                           std::string superInternal,
                           u2 majorVersion)
    : this_internal_(std::move(thisInternal)),
      super_internal_(std::move(superInternal)),
      major_version_(majorVersion) {}

u2 ClassBuilder::addEntry(u1 tag, std::vector<u1> body) {
    cp_.push_back(RawEntry{tag, std::move(body)});
    if (cp_.size() > 0xFFFE) {

        throw std::runtime_error("classfile: constant pool overflow");
    }
    return static_cast<u2>(cp_.size());
}

u2 ClassBuilder::findUtf8(std::string_view s) const {
    auto it = utf8_index_.find(std::string(s));
    return it == utf8_index_.end() ? 0 : it->second;
}

u2 ClassBuilder::utf8(std::string_view s) {
    if (u2 existing = findUtf8(s)) return existing;
    if (s.size() > 0xFFFF) {
        throw std::runtime_error("classfile: utf8 too long");
    }
    std::vector<u1> body;
    body.reserve(2 + s.size());
    be16(body, static_cast<u2>(s.size()));
    body.insert(body.end(), s.begin(), s.end());
    u2 idx = addEntry(CP_Utf8, std::move(body));
    utf8_index_.emplace(std::string(s), idx);
    return idx;
}

u2 ClassBuilder::classRef(std::string_view internalName) {
    u2 nameIdx = utf8(internalName);
    auto it = class_index_.find(nameIdx);
    if (it != class_index_.end()) return it->second;
    std::vector<u1> body;
    be16(body, nameIdx);
    u2 idx = addEntry(CP_Class, std::move(body));
    class_index_.emplace(nameIdx, idx);
    return idx;
}

u2 ClassBuilder::nameAndType(std::string_view name, std::string_view desc) {
    u2 nameIdx = utf8(name);
    u2 descIdx = utf8(desc);
    uint64_t key = (uint64_t)nameIdx << 16 | descIdx;
    auto it = nat_index_.find(key);
    if (it != nat_index_.end()) return it->second;
    std::vector<u1> body;
    be16(body, nameIdx);
    be16(body, descIdx);
    u2 idx = addEntry(CP_NameAndType, std::move(body));
    nat_index_.emplace(key, idx);
    return idx;
}

static uint64_t make_ref_key(u1 tag, u2 clsIdx, u2 natIdx) {
    return (uint64_t)tag << 40 | (uint64_t)clsIdx << 16 | natIdx;
}

u2 ClassBuilder::methodRef(std::string_view klass,
                           std::string_view name,
                           std::string_view desc) {
    u2 clsIdx = classRef(klass);
    u2 natIdx = nameAndType(name, desc);
    uint64_t key = make_ref_key(CP_Methodref, clsIdx, natIdx);
    auto it = ref_index_.find(key);
    if (it != ref_index_.end()) return it->second;
    std::vector<u1> body;
    be16(body, clsIdx);
    be16(body, natIdx);
    u2 idx = addEntry(CP_Methodref, std::move(body));
    ref_index_.emplace(key, idx);
    return idx;
}

u2 ClassBuilder::fieldRef(std::string_view klass,
                          std::string_view name,
                          std::string_view desc) {
    u2 clsIdx = classRef(klass);
    u2 natIdx = nameAndType(name, desc);
    uint64_t key = make_ref_key(CP_Fieldref, clsIdx, natIdx);
    auto it = ref_index_.find(key);
    if (it != ref_index_.end()) return it->second;
    std::vector<u1> body;
    be16(body, clsIdx);
    be16(body, natIdx);
    u2 idx = addEntry(CP_Fieldref, std::move(body));
    ref_index_.emplace(key, idx);
    return idx;
}

u2 ClassBuilder::stringRef(std::string_view s) {
    u2 sIdx = utf8(s);
    std::vector<u1> body;
    be16(body, sIdx);
    return addEntry(CP_String, std::move(body));
}

void ClassBuilder::addNativeMethod(std::string_view name,
                                   std::string_view descriptor,
                                   u2 accessFlags) {
    MethodInfo m{};
    m.access_flags = accessFlags | ACC_NATIVE;
    m.name_index = utf8(name);
    m.descriptor_index = utf8(descriptor);

    methods_.push_back(std::move(m));
}

void ClassBuilder::addCodedMethod(std::string_view name,
                                  std::string_view descriptor,
                                  u2 accessFlags,
                                  std::vector<u1> code,
                                  u2 maxStack,
                                  u2 maxLocals) {

    if (code_utf8_ == 0) code_utf8_ = utf8("Code");
    std::vector<u1> attrBody;
    be16(attrBody, maxStack);
    be16(attrBody, maxLocals);
    be32(attrBody, static_cast<u4>(code.size()));
    attrBody.insert(attrBody.end(), code.begin(), code.end());
    be16(attrBody, 0);
    be16(attrBody, 0);

    std::vector<u1> attr;
    be16(attr, code_utf8_);
    be32(attr, static_cast<u4>(attrBody.size()));
    attr.insert(attr.end(), attrBody.begin(), attrBody.end());

    MethodInfo m{};
    m.access_flags = accessFlags;
    m.name_index = utf8(name);
    m.descriptor_index = utf8(descriptor);
    m.code_attr = std::move(attr);
    methods_.push_back(std::move(m));
}

std::vector<u1> ClassBuilder::build() {

    u2 thisClass  = classRef(this_internal_);
    u2 superClass = classRef(super_internal_);
    // Resolve interface class references BEFORE the constant pool is emitted:
    // classRef() appends to cp_, so any call after the pool is written would
    // leave the interface index pointing at a non-existent entry.
    std::vector<u2> ifaceIdx;
    ifaceIdx.reserve(interfaces_.size());
    for (const auto& itf : interfaces_)
        ifaceIdx.push_back(classRef(itf));

    std::vector<u1> out;
    out.reserve(256);

    be32(out, 0xCAFEBABE);
    be16(out, 0);
    be16(out, major_version_);

    be16(out, static_cast<u2>(cp_.size() + 1));

    for (const auto& e : cp_) {
        out.push_back(e.tag);
        out.insert(out.end(), e.body.begin(), e.body.end());
    }

    be16(out, access_flags_);
    be16(out, thisClass);
    be16(out, superClass);
    be16(out, static_cast<u2>(ifaceIdx.size()));
    for (u2 idx : ifaceIdx)
        be16(out, idx);

    be16(out, 0);

    be16(out, static_cast<u2>(methods_.size()));
    for (const auto& m : methods_) {
        be16(out, m.access_flags);
        be16(out, m.name_index);
        be16(out, m.descriptor_index);
        if (m.code_attr.empty()) {
            be16(out, 0);
        } else {
            be16(out, 1);
            out.insert(out.end(), m.code_attr.begin(), m.code_attr.end());
        }
    }

    be16(out, 0);
    return out;
}

// jni_lookup.cpp（原独立编译单元，已并入本文件）
#include <cstdlib>

namespace proxy_server {

// v1.1.6.7: 逐条绑定探查日志（每次注入刷 30+ 行）默认静默，设环境变量 TP_VERBOSE_JNI=1 恢复
static bool JniVerbose() {
    static int cached = -1;
    if (cached < 0) {
        const char* e = std::getenv("TP_VERBOSE_JNI");
        cached = (e && e[0] && e[0] != '0') ? 1 : 0;
    }
    return cached == 1;
}
jmethodID findMethodByDescriptor(jclass klass, const char* desc, bool wantStatic) {
    jint count = 0;
    jmethodID* mids = nullptr;
    if (g_jvmti->GetClassMethods(klass, &count, &mids) != JVMTI_ERROR_NONE)
        return nullptr;
    jmethodID hit = nullptr;
    for (jint i = 0; i < count && !hit; ++i) {
        char *n = nullptr, *s = nullptr, *g = nullptr;
        if (g_jvmti->GetMethodName(mids[i], &n, &s, &g) != JVMTI_ERROR_NONE)
            continue;
        jint mods = 0;
        g_jvmti->GetMethodModifiers(mids[i], &mods);
        bool isStatic = (mods & 0x0008) != 0;
        if (s && std::strcmp(s, desc) == 0 && isStatic == wantStatic) {
            hit = mids[i];
            if (JniVerbose())
                LogText(logtext::LT_FINDMETHODBYDESCRIPTOR_01, desc, wantStatic ? 1 : 0, n ? n : "?");
        }
        if (n)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(n));
        if (s)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
        if (g)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(g));
    }
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(mids));
    return hit;
}

int findMethodsByDescriptor(jclass klass, const char* desc, bool wantStatic, jmethodID* out, int maxOut) {
    jint count = 0;
    jmethodID* mids = nullptr;
    if (g_jvmti->GetClassMethods(klass, &count, &mids) != JVMTI_ERROR_NONE)
        return 0;
    int n = 0;
    for (jint i = 0; i < count && n < maxOut; ++i) {
        char *nm = nullptr, *s = nullptr, *g = nullptr;
        if (g_jvmti->GetMethodName(mids[i], &nm, &s, &g) != JVMTI_ERROR_NONE)
            continue;
        jint mods = 0;
        g_jvmti->GetMethodModifiers(mids[i], &mods);
        bool isStatic = (mods & 0x0008) != 0;
        if (s && std::strcmp(s, desc) == 0 && isStatic == wantStatic) {
            out[n++] = mids[i];
            if (JniVerbose())
                LogText(logtext::LT_FINDMETHODSBYDESCRIPTOR_01, desc, n - 1, nm ? nm : "?");
        }
        if (nm)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(nm));
        if (s)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
        if (g)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(g));
    }
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(mids));
    return n;
}

jmethodID findMethodByDescriptorExcept(jclass klass, const char* desc, bool wantStatic, const char* const* excl,
                                       int nExcl) {
    jint count = 0;
    jmethodID* mids = nullptr;
    if (g_jvmti->GetClassMethods(klass, &count, &mids) != JVMTI_ERROR_NONE)
        return nullptr;
    jmethodID hit = nullptr;
    for (jint i = 0; i < count && !hit; ++i) {
        char *nm = nullptr, *s = nullptr, *g = nullptr;
        if (g_jvmti->GetMethodName(mids[i], &nm, &s, &g) != JVMTI_ERROR_NONE)
            continue;
        jint mods = 0;
        g_jvmti->GetMethodModifiers(mids[i], &mods);
        bool isStatic = (mods & 0x0008) != 0;
        bool excluded = false;
        for (int e = 0; nm && e < nExcl; ++e)
            if (std::strcmp(nm, excl[e]) == 0) {
                excluded = true;
                break;
            }
        if (!excluded && s && std::strcmp(s, desc) == 0 && isStatic == wantStatic) {
            hit = mids[i];
            if (JniVerbose())
                LogText(logtext::LT_FINDMETHODBYDESCRIPTOREXCEPT_01, desc, nm ? nm : "?");
        }
        if (nm)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(nm));
        if (s)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
        if (g)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(g));
    }
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(mids));
    return hit;
}

jfieldID findFieldByDescriptor(jclass klass, const char* desc, bool wantStatic) {
    jint count = 0;
    jfieldID* fids = nullptr;
    if (g_jvmti->GetClassFields(klass, &count, &fids) != JVMTI_ERROR_NONE)
        return nullptr;
    jfieldID hit = nullptr;
    for (jint i = 0; i < count && !hit; ++i) {
        char *n = nullptr, *s = nullptr, *g = nullptr;
        if (g_jvmti->GetFieldName(klass, fids[i], &n, &s, &g) != JVMTI_ERROR_NONE)
            continue;
        jint mods = 0;
        g_jvmti->GetFieldModifiers(klass, fids[i], &mods);
        bool isStatic = (mods & 0x0008) != 0;
        if (s && std::strcmp(s, desc) == 0 && isStatic == wantStatic) {
            hit = fids[i];
            if (JniVerbose())
                LogText(logtext::LT_FINDFIELDBYDESCRIPTOR_01, desc, wantStatic ? 1 : 0, n ? n : "?");
        }
        if (n)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(n));
        if (s)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
        if (g)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(g));
    }
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(fids));
    return hit;
}

jclass findLoadedBySig(JNIEnv* env, const char* sig) {
    jint count = 0;
    jclass* classes = nullptr;
    if (g_jvmti->GetLoadedClasses(&count, &classes) != JVMTI_ERROR_NONE)
        return nullptr;
    jclass hit = nullptr;
    for (jint i = 0; i < count; ++i) {
        char* s = nullptr;
        if (g_jvmti->GetClassSignature(classes[i], &s, nullptr) != JVMTI_ERROR_NONE)
            continue;
        if (s && std::strcmp(s, sig) == 0) {
            hit = (jclass)env->NewLocalRef(classes[i]);
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
            break;
        }
        if (s)
            g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(s));
    }
    for (jint i = 0; i < count; ++i)
        env->DeleteLocalRef(classes[i]);
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(classes));
    return hit;
}

jclass loadOrFind(JNIEnv* env, jobject mcLoader, const char* dot, const char* sig, bool quiet) {
    jclass c = LoadClassInLoader(env, mcLoader, dot);
    if (!c)
        c = findLoadedBySig(env, sig);
    if (!c && !quiet)
        LogText(logtext::LT_BSERVER_01, dot);
    return c;
}

} // namespace proxy_server

std::string JniClassName(JNIEnv* env, jobject o) {
    if (!o || !g_jvmti)
        return {};
    jclass c = env->GetObjectClass(o);
    if (!c)
        return {};
    char* sig = nullptr;
    jvmtiError rc = g_jvmti->GetClassSignature(c, &sig, nullptr);
    env->DeleteLocalRef(c);
    if (rc != JVMTI_ERROR_NONE || !sig)
        return {};
    std::string out;
    const char* p = sig;
    if (*p == 'L') {
        ++p;
        for (; *p && *p != ';'; ++p)
            out.push_back(*p == '/' ? '.' : *p);
    } else
        out = sig;
    g_jvmti->Deallocate(reinterpret_cast<unsigned char*>(sig));
    return out;
}

// class_edit.cpp

#include <string>

u2 ClassFileEditor::rd16(const u1*& p) {
    u2 v = (u2(p[0]) << 8) | p[1];
    p += 2;
    return v;
}

u4 ClassFileEditor::rd32(const u1*& p) {
    u4 v = (u4(p[0]) << 24) | (u4(p[1]) << 16) | (u4(p[2]) << 8) | p[3];
    p += 4;
    return v;
}

void ClassFileEditor::wr16(std::vector<u1>& o, u2 v) {
    o.push_back(u1(v >> 8));
    o.push_back(u1(v & 0xFF));
}

void ClassFileEditor::wr32(std::vector<u1>& o, u4 v) {
    o.push_back(u1((v >> 24) & 0xFF));
    o.push_back(u1((v >> 16) & 0xFF));
    o.push_back(u1((v >>  8) & 0xFF));
    o.push_back(u1( v        & 0xFF));
}

void ClassFileEditor::copyN(std::vector<u1>& out, const u1*& p, size_t n) {
    out.insert(out.end(), p, p + n);
    p += n;
}

size_t ClassFileEditor::cpBodySize(u1 tag, const u1* p) {
    switch (tag) {
        case CP_Utf8: {
            u2 len = (u2(p[0]) << 8) | p[1];
            return 2 + len;
        }
        case CP_Class:
        case CP_String:
        case 16 :
        case 19 :
        case 20 :
            return 2;
        case CP_Fieldref:
        case CP_Methodref:
        case CP_InterfaceMethodref:
        case CP_NameAndType:
        case 3  :
        case 4  :
        case 18 :
        case 17 :
            return 4;
        case 5  :
        case 6  :
            return 8;
        case 15 :
            return 3;
        default:
            throw std::runtime_error(
                "class_edit: unknown constant pool tag " + std::to_string((int)tag));
    }
}

ClassFileEditor::ClassFileEditor(const u1* bytes, size_t length) {
    parse(bytes, bytes + length);
}

void ClassFileEditor::parse(const u1* p, const u1* end) {
    if (end - p < 10) throw std::runtime_error("class_edit: too short");
    magic_ = rd32(p);
    if (magic_ != 0xCAFEBABE) throw std::runtime_error("class_edit: bad magic");
    minor_version_ = rd16(p);
    major_version_ = rd16(p);
    u2 cpCount = rd16(p);
    cp_.clear();
    cp_.push_back(CpEntry{});

    auto ensure = [&](size_t n) {
        if (static_cast<size_t>(end - p) < n)
            throw std::runtime_error("class_edit: truncated class file");
    };

    for (u2 i = 1; i < cpCount; ++i) {
        ensure(1);
        u1 tag = *p++;
        size_t bodyLen = cpBodySize(tag, p);
        ensure(bodyLen);
        CpEntry e;
        e.tag = tag;
        e.body.assign(p, p + bodyLen);
        e.wide = (tag == 5 || tag == 6);
        p += bodyLen;
        cp_.push_back(std::move(e));
        if (e.wide) {
            cp_.push_back(CpEntry{});
            ++i;
        }
    }

    ensure(8);
    access_flags_ = rd16(p);
    this_class_   = rd16(p);
    super_class_  = rd16(p);

    u2 ifCount = rd16(p);
    interfaces_.clear();
    interfaces_.reserve(ifCount);
    for (u2 i = 0; i < ifCount; ++i) {
        ensure(2);
        interfaces_.push_back(rd16(p));
    }

    // v1.1.8.7: this_class_ 直接当常量池下标用，之前没有上限校验，也没有校验
    // Class 项 body 是否真有两字节,畸形 class 会在这里越界读。
    if (this_class_ && this_class_ < cp_.size() && cp_[this_class_].tag == CP_Class &&
        cp_[this_class_].body.size() >= 2) {
        u2 nameIdx = (u2(cp_[this_class_].body[0]) << 8) | cp_[this_class_].body[1];
        this_name_ = cpUtf8Value(nameIdx);
    }

    const u1* fieldsStart = p;
    u2 fieldCount = rd16(p);
    for (u2 i = 0; i < fieldCount; ++i) {
        ensure(8);
        p += 6;
        u2 attrCount = rd16(p);
        for (u2 j = 0; j < attrCount; ++j) {
            ensure(6);
            p += 2;
            u4 attrLen = rd32(p);
            ensure(attrLen);
            p += attrLen;
        }
    }
    fields_raw_.assign(fieldsStart, p);

    u2 methodCount = rd16(p);
    methods_.clear();
    methods_.reserve(methodCount);
    for (u2 i = 0; i < methodCount; ++i) {
        ensure(6);
        MethodInfo m;
        m.access_flags     = rd16(p);
        m.name_index       = rd16(p);
        m.descriptor_index = rd16(p);
        const u1* attrsStart = p;
        u2 attrCount = rd16(p);
        for (u2 j = 0; j < attrCount; ++j) {
            ensure(6);
            p += 2;
            u4 attrLen = rd32(p);
            ensure(attrLen);
            p += attrLen;
        }
        m.attributes_raw_.assign(attrsStart, p);
        methods_.push_back(std::move(m));
    }

    class_attrs_raw_.assign(p, end);
}

std::string ClassFileEditor::cpUtf8Value(u2 idx) const {
    if (idx == 0 || idx >= cp_.size()) return {};
    const CpEntry& e = cp_[idx];
    if (e.tag != CP_Utf8) return {};
    if (e.body.size() < 2) return {};
    u2 len = (u2(e.body[0]) << 8) | e.body[1];
    // v1.1.8.7: 此前只校验了 body.size() >= 2，没有校验 len 与剩余长度的关系。
    // 畸形/被截断的 class 文件里 len 可能大于实际剩余字节，std::string(data+2, len)
    // 会读到 vector 末尾之外（UB，注入类时崩 A 端）。这里按可用长度收敛。
    size_t avail = e.body.size() - 2;
    if (static_cast<size_t>(len) > avail) len = static_cast<u2>(avail);
    return std::string(reinterpret_cast<const char*>(e.body.data() + 2), len);
}

u2 ClassFileEditor::findUtf8(std::string_view s) const {
    for (u2 i = 1; i < cp_.size(); ++i) {
        if (cp_[i].tag != CP_Utf8) continue;
        if (cp_[i].body.size() < 2) continue;
        u2 len = (u2(cp_[i].body[0]) << 8) | cp_[i].body[1];
        if (len != s.size()) continue;
        // v1.1.8.7: len 与 s.size() 相等还不够,body 里必须真的装得下 2+len 字节，
        // 否则 memcmp 读到 body 末尾之外（UB）。常量池被改坏时这条最容易踩。
        if (cp_[i].body.size() < size_t(2) + size_t(len)) continue;
        if (std::memcmp(cp_[i].body.data() + 2, s.data(), len) == 0) {
            return i;
        }
    }
    return 0;
}

u2 ClassFileEditor::addRawEntry(u1 tag, std::vector<u1> body, bool wide) {
    CpEntry e;
    e.tag = tag;
    e.body = std::move(body);
    e.wide = wide;
    u2 idx = static_cast<u2>(cp_.size());
    cp_.push_back(std::move(e));
    if (wide) cp_.push_back(CpEntry{});
    return idx;
}

u2 ClassFileEditor::addUtf8(std::string_view s) {
    if (u2 e = findUtf8(s)) return e;
    std::vector<u1> body;
    body.reserve(2 + s.size());
    wr16(body, static_cast<u2>(s.size()));
    body.insert(body.end(), s.begin(), s.end());
    return addRawEntry(CP_Utf8, std::move(body));
}

u2 ClassFileEditor::addClass(std::string_view internalName) {
    u2 nameIdx = addUtf8(internalName);

    for (u2 i = 1; i < cp_.size(); ++i) {
        if (cp_[i].tag == CP_Class &&
            cp_[i].body.size() == 2 &&
            ((u2(cp_[i].body[0]) << 8) | cp_[i].body[1]) == nameIdx) {
            return i;
        }
    }
    std::vector<u1> body;
    wr16(body, nameIdx);
    return addRawEntry(CP_Class, std::move(body));
}

u2 ClassFileEditor::addNameAndType(std::string_view name, std::string_view desc) {
    u2 nameIdx = addUtf8(name);
    u2 descIdx = addUtf8(desc);
    for (u2 i = 1; i < cp_.size(); ++i) {
        if (cp_[i].tag == CP_NameAndType && cp_[i].body.size() == 4) {
            u2 n = (u2(cp_[i].body[0]) << 8) | cp_[i].body[1];
            u2 d = (u2(cp_[i].body[2]) << 8) | cp_[i].body[3];
            if (n == nameIdx && d == descIdx) return i;
        }
    }
    std::vector<u1> body;
    wr16(body, nameIdx);
    wr16(body, descIdx);
    return addRawEntry(CP_NameAndType, std::move(body));
}

u2 ClassFileEditor::addMethodRef(std::string_view klass,
                                 std::string_view name,
                                 std::string_view desc) {
    u2 clsIdx = addClass(klass);
    u2 natIdx = addNameAndType(name, desc);
    for (u2 i = 1; i < cp_.size(); ++i) {
        if (cp_[i].tag == CP_Methodref && cp_[i].body.size() == 4) {
            u2 c = (u2(cp_[i].body[0]) << 8) | cp_[i].body[1];
            u2 n = (u2(cp_[i].body[2]) << 8) | cp_[i].body[3];
            if (c == clsIdx && n == natIdx) return i;
        }
    }
    std::vector<u1> body;
    wr16(body, clsIdx);
    wr16(body, natIdx);
    return addRawEntry(CP_Methodref, std::move(body));
}

std::vector<u1> ClassFileEditor::shiftStackMap(const std::vector<u1>& body, u4 delta) {
    if (body.empty()) return body;
    const u1* p = body.data();
    const u1* end = p + body.size();
    // v1.1.8.7: 原来只判 < 2 就往下读 p[2]（tag 字节），body 恰好 2 字节时越界。
    if (end - p < 3) return body;
    u2 numEntries = (u2(p[0]) << 8) | p[1];
    if (numEntries == 0) return body;

    u1 tag = p[2];
    std::vector<u1> out;
    out.reserve(body.size() + 3);

    out.push_back(p[0]);
    out.push_back(p[1]);

    const u1* framePtr = p + 3;
    u4 oldOffset = 0;
    bool wrote = false;
    // v1.1.8.7: framePtr[0..1] 的每一处读取都补尾部校验，防截断 StackMapTable 越界。
    auto hasTwo = [&]() { return (end - framePtr) >= 2; };

    auto emitU16Delta = [&](u2 newTag, u4 offset) {
        out.push_back(u1(newTag));
        out.push_back(u1((offset >> 8) & 0xFF));
        out.push_back(u1(offset & 0xFF));
    };

    if (tag <= 63) {

        oldOffset = tag;
        u4 newOffset = oldOffset + delta;
        if (newOffset <= 63) {
            out.push_back(u1(newOffset));
        } else {

            emitU16Delta(251, newOffset);
        }
        wrote = true;
    } else if (tag >= 64 && tag <= 127) {

        oldOffset = tag - 64;
        u4 newOffset = oldOffset + delta;
        if (newOffset <= 63) {
            out.push_back(u1(64 + newOffset));

        } else {

            emitU16Delta(247, newOffset);
        }
        wrote = true;
    } else if (tag == 247) {

        if (!hasTwo()) return body;   // v1.1.8.7: 截断的 StackMapTable 直接放弃改写
        oldOffset = (u4(framePtr[0]) << 8) | framePtr[1];
        u4 newOffset = oldOffset + delta;
        out.push_back(tag);
        out.push_back(u1((newOffset >> 8) & 0xFF));
        out.push_back(u1(newOffset & 0xFF));
        framePtr += 2;
        wrote = true;
    } else if (tag >= 248 && tag <= 250) {

        if (!hasTwo()) return body;   // v1.1.8.7: 截断的 StackMapTable 直接放弃改写
        oldOffset = (u4(framePtr[0]) << 8) | framePtr[1];
        u4 newOffset = oldOffset + delta;
        out.push_back(tag);
        out.push_back(u1((newOffset >> 8) & 0xFF));
        out.push_back(u1(newOffset & 0xFF));
        framePtr += 2;
        wrote = true;
    } else if (tag == 251) {

        if (!hasTwo()) return body;   // v1.1.8.7: 截断的 StackMapTable 直接放弃改写
        oldOffset = (u4(framePtr[0]) << 8) | framePtr[1];
        u4 newOffset = oldOffset + delta;
        out.push_back(tag);
        out.push_back(u1((newOffset >> 8) & 0xFF));
        out.push_back(u1(newOffset & 0xFF));
        framePtr += 2;
        wrote = true;
    } else if (tag >= 252 && tag <= 254) {

        if (!hasTwo()) return body;   // v1.1.8.7: 截断的 StackMapTable 直接放弃改写
        oldOffset = (u4(framePtr[0]) << 8) | framePtr[1];
        u4 newOffset = oldOffset + delta;
        out.push_back(tag);
        out.push_back(u1((newOffset >> 8) & 0xFF));
        out.push_back(u1(newOffset & 0xFF));
        framePtr += 2;
        wrote = true;
    } else if (tag == 255) {

        if (!hasTwo()) return body;   // v1.1.8.7: 截断的 StackMapTable 直接放弃改写
        oldOffset = (u4(framePtr[0]) << 8) | framePtr[1];
        u4 newOffset = oldOffset + delta;
        out.push_back(tag);
        out.push_back(u1((newOffset >> 8) & 0xFF));
        out.push_back(u1(newOffset & 0xFF));
        framePtr += 2;
        wrote = true;
    }

    if (!wrote) {

        return body;
    }

    out.insert(out.end(), framePtr, end);
    return out;
}

std::vector<u1> ClassFileEditor::shiftLineNumberTable(const std::vector<u1>& body, u4 delta) {
    if (body.size() < 2) return body;
    std::vector<u1> out = body;
    u2 count = (u2(body[0]) << 8) | body[1];
    if (2 + size_t(count) * 4 > body.size()) return body;
    for (u2 i = 0; i < count; ++i) {
        size_t off = 2 + i * 4;
        u4 startPc = (u4(out[off]) << 8) | out[off + 1];
        startPc += delta;
        out[off]     = u1((startPc >> 8) & 0xFF);
        out[off + 1] = u1(startPc & 0xFF);
    }
    return out;
}

std::vector<u1> ClassFileEditor::shiftLocalVarTable(const std::vector<u1>& body, u4 delta) {

    if (body.size() < 2) return body;
    std::vector<u1> out = body;
    u2 count = (u2(body[0]) << 8) | body[1];
    const size_t entrySize = 10;
    if (2 + size_t(count) * entrySize > body.size()) return body;
    for (u2 i = 0; i < count; ++i) {
        size_t off = 2 + i * entrySize;
        u2 startPc = (u2(out[off]) << 8) | out[off + 1];
        u2 length  = (u2(out[off + 2]) << 8) | out[off + 3];

        if (startPc == 0) {
            length = static_cast<u2>(length + delta);
            out[off + 2] = u1((length >> 8) & 0xFF);
            out[off + 3] = u1(length & 0xFF);
        } else {
            startPc = static_cast<u2>(startPc + delta);
            out[off]     = u1((startPc >> 8) & 0xFF);
            out[off + 1] = u1(startPc & 0xFF);
        }
    }
    return out;
}

bool ClassFileEditor::prependToMethodCode(std::string_view name,
                                          std::string_view desc,
                                          const std::vector<u1>& insertion,
                                          u2 extraStack) {
    u2 nameIdx = findUtf8(name);
    u2 descIdx = findUtf8(desc);
    if (!nameIdx || !descIdx) return false;

    for (auto& m : methods_) {
        if (m.name_index != nameIdx || m.descriptor_index != descIdx) continue;

        u2 codeUtf8 = findUtf8("Code");
        if (!codeUtf8) codeUtf8 = addUtf8("Code");

        m.attributes_raw_ = rebuildCodeAttribute(
            m.attributes_raw_, codeUtf8, insertion, extraStack);
        return true;
    }
    return false;
}

std::vector<u1> ClassFileEditor::rebuildCodeAttribute(
        const std::vector<u1>& originalAttrs,
        u2 codeAttrNameIdx,
        const std::vector<u1>& insertion,
        u2 extraStack) const {

    const u1* p   = originalAttrs.data();
    const u1* end = p + originalAttrs.size();
    if (end - p < 2) return originalAttrs;
    u2 attrCount = rd16(p);

    auto ensure = [&](size_t n) {
        if (static_cast<size_t>(end - p) < n)
            throw std::runtime_error("class_edit: truncated code attribute");
    };

    std::vector<u1> out;
    wr16(out, attrCount);

    for (u2 i = 0; i < attrCount; ++i) {
        ensure(6);
        u2 nameIdx = rd16(p);
        u4 attrLen = rd32(p);
        ensure(attrLen);
        const u1* attrEnd = p + attrLen;

        if (nameIdx != codeAttrNameIdx) {

            wr16(out, nameIdx);
            wr32(out, attrLen);
            out.insert(out.end(), p, attrEnd);
            p = attrEnd;
            continue;
        }

        // v1.1.8.9: 原来这一段的 ensure() 只对整段缓冲的 end 校验，不看本属性的 attrEnd。
        // attrLen 被写小（或属性本身畸形）时会读进下一个属性，随后又 p = attrEnd 跳回去，
        // 相当于用别的属性的字节拼 code。改为全部按 attrEnd 校验。
        if (static_cast<size_t>(attrEnd - p) < 8)
            throw std::runtime_error("class_edit: code attribute shorter than header");
        u2 maxStack  = rd16(p);
        u2 maxLocals = rd16(p);
        u4 codeLen   = rd32(p);
        if (static_cast<size_t>(attrEnd - p) < codeLen)
            throw std::runtime_error("class_edit: code length exceeds attribute");
        const u1* codeBytes = p;
        p += codeLen;
        if (static_cast<size_t>(attrEnd - p) < 2)
            throw std::runtime_error("class_edit: exception table missing");
        u2 excCount = rd16(p);
        const u1* excStart = p;
        if (static_cast<size_t>(attrEnd - p) < size_t(excCount) * 8)
            throw std::runtime_error("class_edit: truncated exception table");
        p += size_t(excCount) * 8;
        if (static_cast<size_t>(attrEnd - p) < 2)
            throw std::runtime_error("class_edit: inner attribute count missing");
        u2 innerAttrCount = rd16(p);
        const u1* innerAttrsStart = p;

        p = attrEnd;

        u4 delta = static_cast<u4>(insertion.size());
        u4 newCodeLen = codeLen + delta;

        u2 newMaxStack = (extraStack > maxStack) ? extraStack : maxStack;

        std::vector<u1> innerAttrsOut;
        wr16(innerAttrsOut, innerAttrCount);
        const u1* ip = innerAttrsStart;
        const u1* ipEnd = attrEnd;
        for (u2 j = 0; j < innerAttrCount; ++j) {
            if (static_cast<size_t>(ipEnd - ip) < 6)
                throw std::runtime_error("class_edit: truncated inner attribute");
            u2 innerNameIdx = rd16(ip);
            u4 innerLen     = rd32(ip);
            if (static_cast<size_t>(ipEnd - ip) < innerLen)
                throw std::runtime_error("class_edit: truncated inner attribute body");
            const u1* innerEnd = ip + innerLen;
            std::vector<u1> innerBody(ip, innerEnd);
            ip = innerEnd;

            std::string innerName = cpUtf8Value(innerNameIdx);
            std::vector<u1> patched;
            if (innerName == "StackMapTable") {
                patched = shiftStackMap(innerBody, delta);
            } else if (innerName == "LineNumberTable") {
                patched = shiftLineNumberTable(innerBody, delta);
            } else if (innerName == "LocalVariableTable" ||
                       innerName == "LocalVariableTypeTable") {
                patched = shiftLocalVarTable(innerBody, delta);
            } else {
                patched = std::move(innerBody);
            }
            wr16(innerAttrsOut, innerNameIdx);
            wr32(innerAttrsOut, static_cast<u4>(patched.size()));
            innerAttrsOut.insert(innerAttrsOut.end(), patched.begin(), patched.end());
        }

        std::vector<u1> excOut;
        wr16(excOut, excCount);
        const u1* ep = excStart;
        for (u2 j = 0; j < excCount; ++j) {
            u2 startPc  = rd16(ep);
            u2 endPc    = rd16(ep);
            u2 handler  = rd16(ep);
            u2 catchTyp = rd16(ep);
            wr16(excOut, static_cast<u2>(startPc + delta));
            wr16(excOut, static_cast<u2>(endPc + delta));
            wr16(excOut, static_cast<u2>(handler + delta));
            wr16(excOut, catchTyp);
        }

        std::vector<u1> codeBody;
        wr16(codeBody, newMaxStack);
        wr16(codeBody, maxLocals);
        wr32(codeBody, newCodeLen);
        codeBody.insert(codeBody.end(), insertion.begin(), insertion.end());
        codeBody.insert(codeBody.end(), codeBytes, codeBytes + codeLen);
        codeBody.insert(codeBody.end(), excOut.begin(), excOut.end());
        codeBody.insert(codeBody.end(), innerAttrsOut.begin(), innerAttrsOut.end());

        wr16(out, nameIdx);
        wr32(out, static_cast<u4>(codeBody.size()));
        out.insert(out.end(), codeBody.begin(), codeBody.end());
    }

    return out;
}

std::vector<u1> ClassFileEditor::serialize() const {
    std::vector<u1> out;
    out.reserve(4096);

    wr32(out, magic_);
    wr16(out, minor_version_);
    wr16(out, major_version_);

    u2 count = static_cast<u2>(cp_.size());
    wr16(out, count);
    for (u2 i = 1; i < cp_.size(); ++i) {
        const CpEntry& e = cp_[i];
        if (e.tag == 0) continue;
        out.push_back(e.tag);
        out.insert(out.end(), e.body.begin(), e.body.end());
    }

    wr16(out, access_flags_);
    wr16(out, this_class_);
    wr16(out, super_class_);
    wr16(out, static_cast<u2>(interfaces_.size()));
    for (u2 x : interfaces_) wr16(out, x);

    out.insert(out.end(), fields_raw_.begin(), fields_raw_.end());

    wr16(out, static_cast<u2>(methods_.size()));
    for (const auto& m : methods_) {
        wr16(out, m.access_flags);
        wr16(out, m.name_index);
        wr16(out, m.descriptor_index);
        out.insert(out.end(), m.attributes_raw_.begin(), m.attributes_raw_.end());
    }

    out.insert(out.end(), class_attrs_raw_.begin(), class_attrs_raw_.end());
    return out;
}

// trampolines.cpp

#include "bootstrap/bootstrap_api.h"
#include "netty/netty_api.h"
#include "b_server/b_server.h"

HookBridge g_hook;

namespace {

void JNICALL Native_trace(JNIEnv* env, jclass, jstring jmsg) {
    try {
        if (!jmsg) return;
        const char* c = env->GetStringUTFChars(jmsg, nullptr);
        if (!c) return;

        jclass sysCls = env->FindClass("java/lang/System");
        jfieldID outFid =
            env->GetStaticFieldID(sysCls, JniS(kJ_0196), JniS(kJ_0197));
        jobject out = env->GetStaticObjectField(sysCls, outFid);
        jclass psCls = env->GetObjectClass(out);
        jmethodID pmid =
            env->GetMethodID(psCls, JniS(kJ_0198), JniS(kJ_0199));

        std::string line = "[TwinProxy][native] ";
        line += c;
        jstring wrapped = env->NewStringUTF(line.c_str());
        env->CallVoidMethod(out, pmid, wrapped);

        env->ReleaseStringUTFChars(jmsg, c);
        env->DeleteLocalRef(wrapped);
        env->DeleteLocalRef(psCls);
        env->DeleteLocalRef(out);
        env->DeleteLocalRef(sysCls);
    } catch (...) {
        LogAndClearException(env, JniS(kJ_0200));
    }
}

void JNICALL Native_onChannelActive(JNIEnv* env,
                                    jclass,
                                    jobject connection,
                                    jobject ctx) {
    try {
        RuntimeCallback callback;
        if (!callback) return;
        LogText(logtext::LT_NATIVE_01,
              (void*)connection, (void*)ctx);

        BServer_SetTargetConnection(env, connection);
        RelayHandler_AttachToPipeline(env, ctx);

        LogText(logtext::LT_NATIVE_02);
    } catch (const std::exception& e) {
        LogText(logtext::LT_ONCHANNELACTIVE_01, e.what());
        LogAndClearException(env, JniS(kJ_0201));
    } catch (...) {
        LogText(logtext::LT_ONCHANNELACTIVE_02);
        LogAndClearException(env, JniS(kJ_0201));
    }
}

}

bool InstallHookBridge(JNIEnv* env) {
    if (g_hook.valid()) return true;
    if (!env) return false;

    jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
    if (!mcLoader) {

        return false;
    }

    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);
    std::string dotted   = internal;
    for (char& ch : dotted) if (ch == '/') ch = '.';

    ClassBuilder cb(internal, "java/lang/Object", 52);
    cb.addNativeMethod(JniS(kJ_0200), JniS(kJ_0199));
    cb.addNativeMethod(JniS(kJ_0201),
                       JniS(kJ_0151));
    std::vector<u1> bytes = cb.build();

    jclass defined = env->DefineClass(
        internal.c_str(),
        mcLoader,
        reinterpret_cast<const jbyte*>(bytes.data()),
        static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0454));
        env->DeleteGlobalRef(mcLoader);
        return false;
    }

    JNINativeMethod natives[] = {
        { const_cast<char*>(JniS(kJ_0200)),
          const_cast<char*>(JniS(kJ_0199)),
          reinterpret_cast<void*>(&Native_trace) },
        { const_cast<char*>(JniS(kJ_0201)),
          const_cast<char*>(JniS(kJ_0151)),
          reinterpret_cast<void*>(&Native_onChannelActive) },
    };
    if (env->RegisterNatives(defined, natives, 2) != 0) {
        LogAndClearException(env, JniS(kJ_0455));
        env->DeleteLocalRef(defined);
        env->DeleteGlobalRef(mcLoader);
        return false;
    }

    jmethodID traceMid =
        env->GetStaticMethodID(defined, JniS(kJ_0200), JniS(kJ_0199));
    jmethodID onActiveMid =
        env->GetStaticMethodID(defined, JniS(kJ_0201),
                               JniS(kJ_0151));
    if (!traceMid || !onActiveMid) {
        LogAndClearException(env, JniS(kJ_0456));
        env->DeleteLocalRef(defined);
        env->DeleteGlobalRef(mcLoader);
        return false;
    }

    g_hook.klass = static_cast<jclass>(env->NewGlobalRef(defined));
    g_hook.trace = traceMid;
    g_hook.onChannelActive = onActiveMid;
    g_hook.internalName = std::move(internal);
    g_hook.dotName      = std::move(dotted);

    env->DeleteLocalRef(defined);
    env->DeleteGlobalRef(mcLoader);
    return true;
}
