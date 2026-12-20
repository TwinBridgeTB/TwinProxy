#pragma once
// 本目录聚合头：由 jvm/flow_obfuscation.h、jvm/classfile.h、jvm/class_edit.h、jvm/jni_lookup.h、jvm/mapped_method.h、jvm/trampolines.h 合并而成。合并边界见下方 [merged] 注释。
// 控制流混淆宏已剥离到 native/obfuscate/obfuscate.h（obfuscate 单元）
#include "../obfuscate/obfuscate.h"

// ---- [merged] classfile.h ----
#include <cstdint>
#include <map>
#include <string>
#include <string_view>
#include <vector>

using u1 = uint8_t;
using u2 = uint16_t;
using u4 = uint32_t;

enum : u1 {
    CP_Utf8               = 1,
    CP_Class              = 7,
    CP_String             = 8,
    CP_Fieldref           = 9,
    CP_Methodref          = 10,
    CP_InterfaceMethodref = 11,
    CP_NameAndType        = 12,
};

enum : u2 {
    ACC_PUBLIC    = 0x0001,
    ACC_PRIVATE   = 0x0002,
    ACC_PROTECTED = 0x0004,
    ACC_STATIC    = 0x0008,
    ACC_FINAL     = 0x0010,
    ACC_SUPER     = 0x0020,
    ACC_NATIVE    = 0x0100,
    ACC_ABSTRACT  = 0x0400,
};

class ClassBuilder {
public:

    ClassBuilder(std::string thisInternal,
                 std::string superInternal,
                 u2 majorVersion = 52);

    u2 utf8(std::string_view s);
    u2 classRef(std::string_view internalName);
    u2 nameAndType(std::string_view name, std::string_view desc);
    u2 methodRef(std::string_view klass, std::string_view name, std::string_view desc);
    u2 fieldRef(std::string_view klass, std::string_view name, std::string_view desc);
    u2 stringRef(std::string_view s);

    void addNativeMethod(std::string_view name,
                         std::string_view descriptor,
                         u2 accessFlags = ACC_PUBLIC | ACC_STATIC | ACC_NATIVE);

    void addCodedMethod(std::string_view name,
                        std::string_view descriptor,
                        u2 accessFlags,
                        std::vector<u1> code,
                        u2 maxStack,
                        u2 maxLocals);

    void setAccessFlags(u2 flags) { access_flags_ = flags; }

    void setInterfaces(std::vector<std::string> interfaceInternalNames) {
        interfaces_ = std::move(interfaceInternalNames);
    }

    std::vector<u1> build();

    const std::string& internalName() const { return this_internal_; }

private:
    struct RawEntry {
        u1 tag;
        std::vector<u1> body;
    };

    u2 addEntry(u1 tag, std::vector<u1> body);
    u2 findUtf8(std::string_view s) const;

    static void be16(std::vector<u1>& out, u2 v);
    static void be32(std::vector<u1>& out, u4 v);

    std::string this_internal_;
    std::string super_internal_;
    u2          major_version_;
    u2          access_flags_ = ACC_PUBLIC | ACC_SUPER;
    std::vector<std::string> interfaces_;

    std::vector<RawEntry>          cp_;
    std::map<std::string, u2>      utf8_index_;
    std::map<u2, u2>               class_index_;
    std::map<uint64_t, u2>         nat_index_;
    std::map<uint64_t, u2>         ref_index_;

    struct MethodInfo {
        u2 access_flags;
        u2 name_index;
        u2 descriptor_index;

        std::vector<u1> code_attr;
    };
    std::vector<MethodInfo> methods_;

    u2 code_utf8_ = 0;
};

// ---- [merged] class_edit.h ----

class ClassFileEditor {
public:

    explicit ClassFileEditor(const u1* bytes, size_t length);

    u2 addUtf8(std::string_view s);
    u2 addClass(std::string_view internalName);
    u2 addNameAndType(std::string_view name, std::string_view desc);
    u2 addMethodRef(std::string_view klass,
                    std::string_view name,
                    std::string_view desc);

    bool prependToMethodCode(std::string_view name,
                             std::string_view desc,
                             const std::vector<u1>& insertion,
                             u2 extraStack);

    std::vector<u1> serialize() const;

    const std::string& thisClassInternalName() const { return this_name_; }

private:

    struct CpEntry {
        u1              tag = 0;
        std::vector<u1> body;
        bool            wide = false;
    };

    std::vector<CpEntry> cp_;

    u2 addRawEntry(u1 tag, std::vector<u1> body, bool wide = false);
    u2 findUtf8(std::string_view s) const;
    std::string cpUtf8Value(u2 idx) const;

    u4 magic_ = 0;
    u2 minor_version_ = 0;
    u2 major_version_ = 0;
    u2 access_flags_ = 0;
    u2 this_class_ = 0;
    u2 super_class_ = 0;
    std::string this_name_;
    std::vector<u2> interfaces_;

    std::vector<u1> fields_raw_;
    std::vector<u1> class_attrs_raw_;

    struct MethodInfo {
        u2 access_flags = 0;
        u2 name_index = 0;
        u2 descriptor_index = 0;

        std::vector<u1> attributes_raw_;
    };
    std::vector<MethodInfo> methods_;

    void parse(const u1* p, const u1* end);
    static u2 rd16(const u1*& p);
    static u4 rd32(const u1*& p);
    static void wr16(std::vector<u1>& o, u2 v);
    static void wr32(std::vector<u1>& o, u4 v);

    static void copyN(std::vector<u1>& out, const u1*& p, size_t n);

    static size_t cpBodySize(u1 tag, const u1* p);

    std::vector<u1> rebuildCodeAttribute(
        const std::vector<u1>& originalAttrs,
        u2 codeAttrNameIdx,
        const std::vector<u1>& insertion,
        u2 extraStack) const;

    static std::vector<u1> shiftStackMap(const std::vector<u1>& originalBody,
                                         u4 delta);

    static std::vector<u1> shiftLineNumberTable(const std::vector<u1>& originalBody,
                                                u4 delta);

    static std::vector<u1> shiftLocalVarTable(const std::vector<u1>& originalBody,
                                              u4 delta);
};

// ---- [merged] jni_lookup.h ----
#include "proxy.h"

// Descriptor fallbacks for classes whose mapped names are unavailable.
// Class lookup results are local references owned by the caller.
namespace proxy_server {
jmethodID findMethodByDescriptor(jclass klass, const char* desc, bool wantStatic);
int findMethodsByDescriptor(jclass klass, const char* desc, bool wantStatic, jmethodID* out, int maxOut);
jmethodID findMethodByDescriptorExcept(jclass klass, const char* desc, bool wantStatic, const char* const* excl,
                                       int nExcl);
jfieldID findFieldByDescriptor(jclass klass, const char* desc, bool wantStatic);
jclass findLoadedBySig(JNIEnv* env, const char* sig);
jclass loadOrFind(JNIEnv* env, jobject mcLoader, const char* dot, const char* sig, bool quiet = false);
} // namespace proxy_server
std::string JniClassName(JNIEnv* env, jobject object);

// ---- [merged] mapped_method.h ----
#include "include/jni.h"

// JNI method lookup prepares the class and searches inherited methods, unlike
// JVMTI GetClassMethods on a class that has only been loaded.
inline jmethodID FindMappedMethod(JNIEnv* env, jclass type, const char* name,
                                 const char* forgeName, const char* descriptor,
                                 bool isStatic = false) {
    if (!env || !type || env->ExceptionCheck()) return nullptr;
    auto lookup = [&](const char* candidate) {
        return isStatic ? env->GetStaticMethodID(type, candidate, descriptor)
                        : env->GetMethodID(type, candidate, descriptor);
    };
    jmethodID method = lookup(name);
    if (method || !env->ExceptionCheck()) return method;
    jthrowable error = env->ExceptionOccurred();
    env->ExceptionClear();
    jclass missing = env->FindClass("java/lang/NoSuchMethodError");
    bool canFallback = missing && env->IsInstanceOf(error, missing);
    if (missing) env->DeleteLocalRef(missing);
    if (!canFallback) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->Throw(error);
    }
    env->DeleteLocalRef(error);
    return canFallback ? lookup(forgeName) : nullptr;
}

// ---- [merged] trampolines.h ----

struct HookBridge {

    jclass    klass       = nullptr;
    jmethodID onChannelActive = nullptr;
    jmethodID trace         = nullptr;

    std::string internalName;
    std::string dotName;

    bool valid() const { return klass != nullptr; }
};

extern HookBridge g_hook;

bool InstallHookBridge(JNIEnv* env);
