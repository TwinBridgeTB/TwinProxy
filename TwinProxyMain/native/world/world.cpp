#include "world/world_api.h"
#include "../jni/jni_strings.h"
#include "logging/log_texts.h"
#include "jvm/jvm_api.h"
#include "bootstrap/bootstrap_api.h"
#include "b_server/b_server.h"
#include <algorithm>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <windows.h>

// v1.1.7.6: A 最近一次快照时刻的坐标/朝向。
namespace {
struct LastPlayerPos {
    std::mutex mtx;
    jdouble x = 0.0, y = 0.0, z = 0.0;
    jfloat yaw = 0.0f, pitch = 0.0f;
};
LastPlayerPos g_lastPos;
} // namespace

void WorldStoreLastPlayerPos(jdouble x, jdouble y, jdouble z, jfloat yaw, jfloat pitch) {
    std::lock_guard<std::mutex> l(g_lastPos.mtx);
    g_lastPos.x = x;
    g_lastPos.y = y;
    g_lastPos.z = z;
    g_lastPos.yaw = yaw;
    g_lastPos.pitch = pitch;
}

void WorldGetLastPlayerPos(jdouble* x, jdouble* y, jdouble* z, jfloat* yaw, jfloat* pitch) {
    std::lock_guard<std::mutex> l(g_lastPos.mtx);
    if (x) *x = g_lastPos.x;
    if (y) *y = g_lastPos.y;
    if (z) *z = g_lastPos.z;
    if (yaw) *yaw = g_lastPos.yaw;
    if (pitch) *pitch = g_lastPos.pitch;
}

namespace {
#define MC (JniS(kJ_0259))
#define LISTENER (JniS(kJ_0260))
#define LEVEL (JniS(kJ_0261))
#define ENTITY (JniS(kJ_0262))
#define PLAYER (JniS(kJ_0263))
#define CACHE (JniS(kJ_0264))
#define STORAGE (JniS(kJ_0265))
#define PACKET(NAME) "net.minecraft.network.protocol.game." NAME

struct Job {
    std::mutex mutex;
    std::condition_variable ready;
    bool done = false, cancelled = false, ok = false;
    jobject task = nullptr, minecraft = nullptr, connection = nullptr;
    SnapshotBoundary boundary = nullptr;
    std::vector<jobject> packets;
};
std::mutex jobsMutex;
std::vector<std::shared_ptr<Job>> jobs;
jobject snapshotLoader = nullptr;
jclass taskClass = nullptr;
jmethodID taskCtor = nullptr;

// v1.2.0.9: captureNow 里已经取到 A 的 RegistryAccess$Frozen，但它当时只是个
jobject g_frozenRegAccess = nullptr;
std::mutex g_frozenRegMutex;

static void StoreFrozenRegistryAccess(JNIEnv* env, jobject frozen) {
    if (!frozen)
        return;
    jobject g = env->NewGlobalRef(frozen);
    if (!g)
        return;
    jobject old = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_frozenRegMutex);
        old = g_frozenRegAccess;
        g_frozenRegAccess = g;
    }
    if (old) env->DeleteGlobalRef(old);
}

static jobject LoadFrozenRegistryAccess() {
    std::lock_guard<std::mutex> lock(g_frozenRegMutex);
    return g_frozenRegAccess;
}

void releasePackets(JNIEnv* env, std::vector<jobject>& packets) {
    for (jobject packet : packets) env->DeleteGlobalRef(packet);
    packets.clear();
}

void captureNow(JNIEnv* env, Job& job) {
    LogText(logtext::LT_SNAPSHOT_03);
    // v1.0.0.7: 阶段看门狗。快照跑在 A 的 Render 线程上，任何阶段一旦异常缓慢
    // （>5s），直接放弃剩余可选数据并抛错，让 runSnapshot 干净收尾,防止
    // Render 线程被拖死导致 A 画面冻结被杀。
    const ULONGLONG guardStart = GetTickCount64();
    auto guardStage = [&](const char* stage) {
        ULONGLONG elapsed = GetTickCount64() - guardStart;
        if (elapsed > 5000)
            throw std::runtime_error(std::string("snapshot guard timeout at stage ") + stage + " elapsed=" +
                                     std::to_string(elapsed) + "ms");
    };
    SnapshotJni j(env, snapshotLoader);
    // Diagnostic: record A's heap headroom at snapshot start. If A dies with a
    // fatal error (e06d7363) while B is joining, this tells us whether the
    // dual-instance memory pressure is the trigger.
    try {
        jobject rt = j.stat(JniS(kJ_0286), JniS(kJ_0287), JniS(kJ_0287), JniS(kJ_0288));
        jlong total = j.longValue(rt, JniS(kJ_0286), JniS(kJ_0289), JniS(kJ_0289), JniS(kJ_0092));
        jlong free = j.longValue(rt, JniS(kJ_0286), JniS(kJ_0290), JniS(kJ_0290), JniS(kJ_0092));
        LogText(logtext::LT_SNAPSHOT_04, (long long)(total >> 20), (long long)(free >> 20));
    } catch (const std::exception& e) {
        LogText(logtext::LT_SNAPSHOT_05, e.what());
    } catch (...) {
        LogText(logtext::LT_SNAPSHOT_06);
    }
    LogText(logtext::LT_SNAPSHOT_07);
    jobject listener = j.object(job.minecraft, MC, JniS(kJ_0169), JniS(kJ_0291), JniS(kJ_0170));
    jobject connection = j.object(listener, LISTENER, JniS(kJ_0169), JniS(kJ_0271), JniS(kJ_0272));
    if (!env->IsSameObject(connection, job.connection)) throw std::runtime_error("A changed connection during snapshot");
    LogText(logtext::LT_SNAPSHOT_08);
    jobject level = j.required(j.get(job.minecraft, MC, "level", "f_91073_", "Lnet/minecraft/client/multiplayer/ClientLevel;"));
    jobject player = j.required(j.get(job.minecraft, MC, "player", "f_91074_", "Lnet/minecraft/client/player/LocalPlayer;"));
    jobject mode = j.get(job.minecraft, MC, "gameMode", "f_91072_", "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;");
    jobject gameType = j.object(mode, JniS(kJ_0292), JniS(kJ_0293), JniS(kJ_0294), JniS(kJ_0281));
    LogText(logtext::LT_SNAPSHOT_09);
    // 1.21.8: ClientPacketListener.registryAccess() already returns RegistryAccess$Frozen.
    jobject frozen = j.object(listener, LISTENER, JniS(kJ_0171), JniS(kJ_0295), JniS(kJ_0172));
    // v1.2.0.9: 存全局，登录包那边要靠它把 dimensionType 换成真实 registry id。
    StoreFrozenRegistryAccess(env, frozen);
    jint id = j.integer(player, ENTITY, JniS(kJ_0232), JniS(kJ_0296), JniS(kJ_0081));
    jdouble x = j.real(player, ENTITY, JniS(kJ_0297), JniS(kJ_0298), JniS(kJ_0299));
    jdouble y = j.real(player, ENTITY, JniS(kJ_0300), JniS(kJ_0301), JniS(kJ_0299));
    jdouble z = j.real(player, ENTITY, JniS(kJ_0302), JniS(kJ_0303), JniS(kJ_0299));
    // v1.1.7.6: B 必须收到一条 position 才会回 ServerboundAcceptTeleportation；
    // handoff 的 Play 迁移就靠那个 ack。这里顺手把朝向也记下来。
    jfloat yaw = j.decimal(player, ENTITY, JniS(kJ_0304), JniS(kJ_0305), JniS(kJ_0306));
    jfloat pitch = j.decimal(player, ENTITY, JniS(kJ_0307), JniS(kJ_0308), JniS(kJ_0306));
    WorldStoreLastPlayerPos(x, y, z, yaw, pitch);
    LogText(logtext::LT_SNAPSHOT_10);
    jobject cache = j.object(level, LEVEL, JniS(kJ_0309), JniS(kJ_0310), JniS(kJ_0311));
    jobject storage = j.get(cache, CACHE, "storage", "f_104410_", "Lnet/minecraft/client/multiplayer/ClientChunkCache$Storage;");
    jint radius = j.getInt(storage, STORAGE, "chunkRadius", "f_104467_");
    jint viewRadius = std::max<jint>(2, radius - 3);
    jint cx = j.getInt(storage, STORAGE, "viewCenterX", "f_104469_");
    jint cz = j.getInt(storage, STORAGE, "viewCenterZ", "f_104470_");
    jobject chunks = j.get(storage, STORAGE, "chunks", "f_104466_", "Ljava/util/concurrent/atomic/AtomicReferenceArray;");
    jobject light = j.object(cache, CACHE, JniS(kJ_0312), JniS(kJ_0313), JniS(kJ_0314));
    auto add = [&](jobject packet) {
        j.required(packet);
        jobject global = j.required(env->NewGlobalRef(packet));
        try { job.packets.push_back(global); } catch (...) { env->DeleteGlobalRef(global); throw; }
        env->DeleteLocalRef(packet);
    };
    jobject levels = j.object(listener, LISTENER, JniS(kJ_0315), JniS(kJ_0316), JniS(kJ_0129));
    jobject dimension = j.object(level, LEVEL, JniS(kJ_0317), JniS(kJ_0318), JniS(kJ_0153));
    // 1.21.8: Level.dimensionTypeRegistration() returns a Holder<DimensionType>.
    jobject dimensionType = j.object(level, LEVEL, JniS(kJ_0319), JniS(kJ_0320), JniS(kJ_0321));
    jobject empty = j.stat(JniS(kJ_0322), JniS(kJ_0254), JniS(kJ_0254), JniS(kJ_0255));
    jobject spawnInfo = j.make("net.minecraft.network.protocol.game.CommonPlayerSpawnInfo",
        JniS(kJ_0323),
        dimensionType, dimension, (jlong)0, gameType, gameType, JNI_FALSE, JNI_FALSE, empty, (jint)0, (jint)0);
    add(j.make(PACKET("ClientboundLoginPacket"),
        JniS(kJ_0324),
        id, JNI_FALSE, levels, (jint)1, viewRadius, viewRadius, JNI_FALSE, JNI_TRUE, JNI_FALSE, spawnInfo, JNI_FALSE));
    add(j.make(PACKET("ClientboundSetChunkCacheRadiusPacket"), JniS(kJ_0012), viewRadius));
    add(j.make(PACKET("ClientboundSetChunkCacheCenterPacket"), JniS(kJ_0120), cx, cz));
    jlong time = j.longValue(level, LEVEL, JniS(kJ_0325), JniS(kJ_0326), JniS(kJ_0092));
    jlong day = j.longValue(level, LEVEL, JniS(kJ_0327), JniS(kJ_0328), JniS(kJ_0092));
    add(j.make(PACKET("ClientboundSetTimePacket"), JniS(kJ_0329), time, day, JNI_TRUE));
    LogText(logtext::LT_SNAPSHOT_11, viewRadius, cx, cz);
    LogText(logtext::LT_SNAPSHOT_12);

    auto each = [&](jobject iterable, auto work, int maxCount = -1, ULONGLONG watchdogMs = 0) {
        ULONGLONG t0 = GetTickCount64();
        jobject iterator = j.object(iterable, JniS(kJ_0330), JniS(kJ_0094), JniS(kJ_0094), JniS(kJ_0095));
        int count = 0;
        while (j.boolean(iterator, JniS(kJ_0331), JniS(kJ_0096), JniS(kJ_0096), JniS(kJ_0089))) {
            if (watchdogMs > 0 && GetTickCount64() - t0 > watchdogMs) {
                LogText(logtext::LT_SNAPSHOT_13, watchdogMs, count);
                break;
            }
            if (maxCount > 0 && count >= maxCount) {
                LogText(logtext::LT_SNAPSHOT_14, count);
                break;
            }
            SnapshotLocalFrame frame(env);
            jobject item = nullptr;
            try {
                item = j.object(iterator, JniS(kJ_0331), JniS(kJ_0097), JniS(kJ_0097), JniS(kJ_0098));
                work(item);
            } catch (const std::exception& e) {
                LogText(logtext::LT_SNAPSHOT_15, e.what());
                LogAndClearException(env, JniS(kJ_0463));
            } catch (...) {
                LogText(logtext::LT_SNAPSHOT_16);
                LogAndClearException(env, JniS(kJ_0463));
            }
            if (item) env->DeleteLocalRef(item);
            ++count;
            if (count % 64 == 0) LogText(logtext::LT_SNAPSHOT_17, count);
        }
        env->DeleteLocalRef(iterator);
    };
    const char* infoType = "net.minecraft.client.multiplayer.PlayerInfo";
    const char* actionType = PACKET("ClientboundPlayerInfoUpdatePacket$Action");
    jobject actions = j.stat(JniS(kJ_0332), JniS(kJ_0075), JniS(kJ_0075), JniS(kJ_0076), j.type(actionType));
    for (const char* name : {"ADD_PLAYER", "UPDATE_GAME_MODE", "UPDATE_LISTED", "UPDATE_LATENCY", "UPDATE_DISPLAY_NAME"}) {
        auto field = env->GetStaticFieldID(j.type(actionType), name, "Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket$Action;");
        j.check();
        jobject action = env->GetStaticObjectField(j.type(actionType), field);
        j.boolean(actions, JniS(kJ_0333), JniS(kJ_0079), JniS(kJ_0079), JniS(kJ_0078), action);
        env->DeleteLocalRef(action);
    }
    jobject entries = j.make(JniS(kJ_0334), JniS(kJ_0011));
    LogText(logtext::LT_SNAPSHOT_18);
    jobject listed = j.object(listener, LISTENER, JniS(kJ_0335), JniS(kJ_0336), JniS(kJ_0337));
    jobject online = j.object(listener, LISTENER, JniS(kJ_0338), JniS(kJ_0339), JniS(kJ_0337));
    jint onlineSize = j.integer(online, JniS(kJ_0333), JniS(kJ_0080), JniS(kJ_0080), JniS(kJ_0081));
    jint listedSize = j.integer(listed, JniS(kJ_0333), JniS(kJ_0080), JniS(kJ_0080), JniS(kJ_0081));
    LogText(logtext::LT_SNAPSHOT_19, (int)onlineSize, (int)listedSize);
    // v1.0.0.6: 遍历物化快照 listed（stream().toList() 结果，不受 Netty 并发修改影响），
    int pIdx = 0;
    int okPlayers = 0;
    each(listed, [&](jobject info) {
        ++pIdx;
        jobject profile = j.object(info, infoType, JniS(kJ_0340), JniS(kJ_0341), JniS(kJ_0274));
        if (!profile) { LogText(logtext::LT_SNAPSHOT_20, pIdx, (int)listedSize); return; }
        jobject uuid = j.object(profile, JniS(kJ_0342), JniS(kJ_0232), JniS(kJ_0232), JniS(kJ_0276));
        if (!uuid) { LogText(logtext::LT_SNAPSHOT_21, pIdx, (int)listedSize); return; }
        jboolean visible = JNI_TRUE; // online==listed(18/18) 全收，跳过 contains 调用
        jint latency = j.integer(info, infoType, JniS(kJ_0343), JniS(kJ_0344), JniS(kJ_0081));
        jobject gm = j.object(info, infoType, JniS(kJ_0345), JniS(kJ_0346), JniS(kJ_0281));
        if (!gm) { LogText(logtext::LT_SNAPSHOT_22, pIdx, (int)listedSize); return; }
        // 跳过 getTabListDisplayName（网易端 Component 懒加载是卡死最大嫌疑），displayName 传 null
        jobject entry = j.make(PACKET("ClientboundPlayerInfoUpdatePacket$Entry"),
            JniS(kJ_0074),
            uuid, profile, visible, latency, gm, (jobject)nullptr, JNI_FALSE, (jint)0, (jobject)nullptr);
        if (!entry) { LogText(logtext::LT_SNAPSHOT_23, pIdx, (int)listedSize); return; }
        j.boolean(entries, JniS(kJ_0333), JniS(kJ_0079), JniS(kJ_0079), JniS(kJ_0078), entry);
        ++okPlayers;
    }, 300);
    LogText(logtext::LT_SNAPSHOT_24, okPlayers, (int)listedSize);
    // v1.3.1.19: 网易 1.21.8 的 ClientboundPlayerInfoUpdatePacket 构造函数会卡死 A 的 Render 线程，
    // 导致自 v1.0.0.8 起这个包一直被 SKIPPED，B 端 playerInfoMap 里从来没有过 A 端玩家/NPC 的档案，
    // 后续 handleAddPlayer 查不到 PlayerInfo 直接 return → NPC/其他玩家不显示。
    // 这里用 AllocObject 跳过 ctor（JNI 版 Unsafe.allocateInstance），再反射填 actions/entries 两个字段；
    // write() 只读这两个字段，不依赖构造函数做的任何初始化。
    if (okPlayers > 0) {
        try {
            const char* pktType = PACKET("ClientboundPlayerInfoUpdatePacket");
            jobject pkt = j.alloc(pktType);
            j.setObject(pkt, j.fieldByType(pktType, "Ljava/util/EnumSet;"), actions);
            j.setObject(pkt, j.fieldByType(pktType, "Ljava/util/List;"), entries);
            add(pkt);   // 内部 NewGlobalRef 并入队，随后释放局部引用
            LogText(logtext::LT_SNAPSHOT_43, okPlayers);
        } catch (const std::exception& e) {
            LogText(logtext::LT_SNAPSHOT_44, e.what());
            LogAndClearException(env, JniS(kJ_0463));
        }
    }
    env->DeleteLocalRef(actions);
    env->DeleteLocalRef(entries);
    LogText(logtext::LT_SNAPSHOT_25);
    guardStage("playerinfo");
    LogText(logtext::LT_SNAPSHOT_26);
    jobject scoreboard = j.object(level, LEVEL, JniS(kJ_0347), JniS(kJ_0348), JniS(kJ_0349));
    jobject teams = j.object(scoreboard, JniS(kJ_0350), JniS(kJ_0351), JniS(kJ_0352), JniS(kJ_0337));
    each(teams, [&](jobject team) {
        add(j.stat(PACKET("ClientboundSetPlayerTeamPacket"), "createAddOrModifyPacket", "m_179332_",
            JniS(kJ_0353), team, JNI_TRUE));
    });
    guardStage("teams");
    bool playerChunk = false;
    jint count = j.integer(chunks, JniS(kJ_0354), JniS(kJ_0355), JniS(kJ_0355), JniS(kJ_0081));
    int chunkCount = 0;
    LogText(logtext::LT_SNAPSHOT_27, (int)count);
    auto scanChunks = [&]() -> int {
        int scanned = 0;
        for (jint i = 0; i < count; ++i) {
            SnapshotLocalFrame frame(env);
            try {
                jobject chunk = j.object(chunks, JniS(kJ_0354), JniS(kJ_0047), JniS(kJ_0047), JniS(kJ_0082), i);
                if (!chunk) continue;
                jobject pos = j.object(chunk, JniS(kJ_0356), JniS(kJ_0357), JniS(kJ_0358), JniS(kJ_0359));
                jint px = j.getInt(pos, "net.minecraft.world.level.ChunkPos", "x", "f_45578_");
                jint pz = j.getInt(pos, "net.minecraft.world.level.ChunkPos", "z", "f_45579_");
                if (std::abs(px - cx) > radius || std::abs(pz - cz) > radius) continue;
                playerChunk |= px == static_cast<int>(std::floor(x / 16.0)) && pz == static_cast<int>(std::floor(z / 16.0));
                add(j.make(PACKET("ClientboundLevelChunkWithLightPacket"),
                    JniS(kJ_0360),
                    chunk, light, (jobject)nullptr, (jobject)nullptr));
                ++scanned;
                if (scanned % 64 == 0) LogText(logtext::LT_SNAPSHOT_28, scanned);
            } catch (const std::exception& e) {
                LogText(logtext::LT_SNAPSHOT_29, (int)i, e.what());
                LogAndClearException(env, JniS(kJ_0464));
            } catch (...) {
                LogText(logtext::LT_SNAPSHOT_30, (int)i);
                LogAndClearException(env, JniS(kJ_0464));
            }
        }
        return scanned;
    };
    chunkCount = scanChunks();
    for (int attempt = 0; attempt < 5 && !playerChunk; ++attempt) {
        LogText(logtext::LT_SNAPSHOT_31, attempt + 1);
        Sleep(100);
        chunkCount = scanChunks();
    }
    if (!playerChunk)
        LogText(logtext::LT_SNAPSHOT_32);
    guardStage("chunks");
    LogText(logtext::LT_SNAPSHOT_33, chunkCount);
    // v1.0.0.10: 网易端 ClientLevel.entitiesForRendering()（m_104735_）调用本身
    LogText(logtext::LT_SNAPSHOT_34);
    guardStage("entities");
    LogText(logtext::LT_SNAPSHOT_35);
    // v1.0.1.1: 网易端 1.21.8 的 ClientboundXxxPacket 构造函数存在大量卡点
    LogText(logtext::LT_SNAPSHOT_36);
    LogText(logtext::LT_MID_LOGIN_17, chunkCount, job.packets.size(), x, y, z);
}

void JNICALL runSnapshot(JNIEnv* env, jobject task) {
    std::shared_ptr<Job> job;
    {
        std::lock_guard<std::mutex> lock(jobsMutex);
        auto it = std::find_if(jobs.begin(), jobs.end(), [&](const auto& entry) { return env->IsSameObject(task, entry->task); });
        if (it == jobs.end()) return;
        job = *it;
        jobs.erase(it);
    }
    bool ok = false;
    try {
        RuntimeCallback callback;
        SnapshotLocalFrame frame(env);
        bool cancelled;
        { std::lock_guard<std::mutex> lock(job->mutex); cancelled = job->cancelled; }
        LogText(logtext::LT_SNAPSHOT_37, (int)cancelled);
        if (callback && !cancelled && job->boundary(env)) {
            LogText(logtext::LT_SNAPSHOT_38);
            captureNow(env, *job);
            ok = true;
        } else {
            LogText(logtext::LT_SNAPSHOT_39, (int)!!callback, (int)cancelled);
        }
    } catch (const std::exception& e) { LogText(logtext::LT_MID_LOGIN_18, e.what()); }
    catch (...) { LogText(logtext::LT_MID_LOGIN_19); }
    LogAndClearException(env, JniS(kJ_0465));
    std::lock_guard<std::mutex> lock(job->mutex);
    if (!ok || job->cancelled) releasePackets(env, job->packets);
    env->DeleteGlobalRef(job->task);
    env->DeleteGlobalRef(job->minecraft);
    env->DeleteGlobalRef(job->connection);
    job->ok = ok && !job->cancelled;
    job->done = true;
    job->ready.notify_all();
}
}

bool InstallWorldSnapshot(JNIEnv* env, jobject loader) {
    if (taskClass && snapshotLoader && taskCtor) return true;
    std::string name = MakeInternalName(GetTrampolinePackage(), GenerateRandomClassName(2, 3));
    ClassBuilder cb(name, "java/lang/Thread", 52);
    u2 ctor = cb.methodRef(JniS(kJ_0103), JniS(kJ_0007), JniS(kJ_0011));
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, {0x2A, 0xB7, u1(ctor >> 8), u1(ctor), 0xB1}, 1, 1);
    cb.addNativeMethod(JniS(kJ_0104), JniS(kJ_0011), ACC_PUBLIC | ACC_NATIVE);
    auto bytes = cb.build();
    jclass cls = env->DefineClass(name.c_str(), loader, reinterpret_cast<const jbyte*>(bytes.data()), (jsize)bytes.size());
    if (!cls) { LogAndClearException(env, JniS(kJ_0466)); return false; }
    JNINativeMethod binding{const_cast<char*>(JniS(kJ_0104)), const_cast<char*>(JniS(kJ_0011)), reinterpret_cast<void*>(&runSnapshot)};
    bool ok = env->RegisterNatives(cls, &binding, 1) == JNI_OK;
    if (ok) taskCtor = env->GetMethodID(cls, JniS(kJ_0007), JniS(kJ_0011));
    if (ok && taskCtor) {
        jobject loaderRef = env->NewGlobalRef(loader);
        jclass classRef = loaderRef ? static_cast<jclass>(env->NewGlobalRef(cls)) : nullptr;
        if (loaderRef && classRef) {
            snapshotLoader = loaderRef;
            taskClass = classRef;
        } else {
            if (loaderRef) env->DeleteGlobalRef(loaderRef);
            if (classRef) env->DeleteGlobalRef(classRef);
        }
    }
    env->DeleteLocalRef(cls);
    LogAndClearException(env, JniS(kJ_0467));
    return taskClass && snapshotLoader && taskCtor;
}

bool CaptureWorldSnapshot(JNIEnv* env, jobject minecraft, jobject connection,
                          SnapshotBoundary boundary, std::vector<jobject>& packets) {
    auto job = std::make_shared<Job>();
    if (!taskClass || !taskCtor || !boundary) return false;
    jobject task = env->NewObject(taskClass, taskCtor);
    if (!task || env->ExceptionCheck()) return false;
    job->task = env->NewGlobalRef(task);
    job->minecraft = env->NewGlobalRef(minecraft);
    job->connection = env->NewGlobalRef(connection);
    job->boundary = boundary;
    auto discard = [&] {
        if (job->task) env->DeleteGlobalRef(job->task);
        if (job->minecraft) env->DeleteGlobalRef(job->minecraft);
        if (job->connection) env->DeleteGlobalRef(job->connection);
    };
    if (!job->task || !job->minecraft || !job->connection) { discard(); env->DeleteLocalRef(task); return false; }
    { std::lock_guard<std::mutex> lock(jobsMutex); jobs.push_back(job); }
    // Run the snapshot on A's render thread (as in upstream 1.20.1). The
    jclass minecraftClass = env->GetObjectClass(minecraft);
    jmethodID execute = minecraftClass ? env->GetMethodID(minecraftClass, JniS(kJ_0142), JniS(kJ_0143)) : nullptr;
    if (minecraftClass) env->DeleteLocalRef(minecraftClass);
    if (execute && !env->ExceptionCheck()) env->CallVoidMethod(minecraft, execute, task);
    env->DeleteLocalRef(task);
    bool failed = !execute || env->ExceptionCheck();
    if (!failed) {
        std::unique_lock<std::mutex> lock(job->mutex);
        if (job->ready.wait_for(lock, std::chrono::seconds(15), [&] { return job->done; })) {
            packets.swap(job->packets);
            return job->ok;
        }
    }
    {
        std::lock_guard<std::mutex> lock(job->mutex);
        job->cancelled = true;
        if (job->done) releasePackets(env, job->packets);
    }
    {
        std::lock_guard<std::mutex> lock(jobsMutex);
        auto it = std::find(jobs.begin(), jobs.end(), job);
        if (it != jobs.end()) { jobs.erase(it); discard(); }
        // A running callback owns its references and discards results after cancellation.
    }
    LogAndClearException(env, JniS(kJ_0468));
    return false;
}

// ================= v1.0.1.7: 手工原版 1.21.8 login 字节 =================
struct RawByteWriter {
    std::vector<uint8_t> b;
    void vint(int v) { uint32_t u = (uint32_t)v; while (u & ~0x7Fu) { b.push_back((uint8_t)((u & 0x7Fu) | 0x80u)); u >>= 7; } b.push_back((uint8_t)u); }
    // v1.0.3.0 (S2): MC FriendlyByteBuf writeInt/writeLong 是大端序。
    // 此前 i32/i64 按小端写，login 包里的 seed/playerId 等整数字段字节序
    // 反了（B 端能过只是因为这些值不受校验）；统一改为大端符合协议。
    void i32(int v) { uint32_t u = (uint32_t)v; b.push_back((uint8_t)((u >> 24) & 0xFF)); b.push_back((uint8_t)((u >> 16) & 0xFF)); b.push_back((uint8_t)((u >> 8) & 0xFF)); b.push_back((uint8_t)(u & 0xFF)); }
    void i64(long long v) { uint64_t u = (uint64_t)v; for (int i = 7; i >= 0; --i) { b.push_back((uint8_t)((u >> (8 * i)) & 0xFF)); } }
    void z(bool v) { b.push_back(v ? 1 : 0); }
    // v1.1.7.5: 772 的 gamemode/previousGamemode 是单字节 i8/u8，不是 VarInt。
    void u8(int v) { b.push_back((uint8_t)(v & 0xFF)); }
    void str(const std::string& s) { vint((int)s.size()); b.insert(b.end(), s.begin(), s.end()); }
    // v1.0.4.3: MC double/float 也是大端序（与 i32/i64 一致）。
    void f64(double v) { uint64_t u; std::memcpy(&u, &v, 8); for (int i = 7; i >= 0; --i) { b.push_back((uint8_t)((u >> (8 * i)) & 0xFF)); } }
    void f32(float v) { uint32_t u; std::memcpy(&u, &v, 4); b.push_back((uint8_t)((u >> 24) & 0xFF)); b.push_back((uint8_t)((u >> 16) & 0xFF)); b.push_back((uint8_t)((u >> 8) & 0xFF)); b.push_back((uint8_t)(u & 0xFF)); }
};

// 通用 record 组件提取（不依赖 srg 方法名）
static jobject RecordCompValue(JNIEnv* env, jobject rec, jclass recCls, int idx, bool& ok) {
    ok = false;
    if (!rec || !recCls)
        return nullptr;
    jclass classCls = env->FindClass("java/lang/Class");
    jmethodID getRC = classCls ? env->GetMethodID(classCls, JniS(kJ_0220), JniS(kJ_0221)) : nullptr;
    jobjectArray rcs = getRC ? (jobjectArray)env->CallObjectMethod(recCls, getRC) : nullptr;
    if (!rcs || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0469));
        if (classCls) env->DeleteLocalRef(classCls);
        return nullptr;
    }
    int n = env->GetArrayLength(rcs);
    if (idx >= n) {
        env->DeleteLocalRef(rcs);
        if (classCls) env->DeleteLocalRef(classCls);
        return nullptr;
    }
    jobject rc = env->GetObjectArrayElement(rcs, idx);
    jclass rcCls = rc ? env->GetObjectClass(rc) : nullptr;
    jmethodID getAcc = rcCls ? env->GetMethodID(rcCls, JniS(kJ_0222), JniS(kJ_0223)) : nullptr;
    jobject acc = getAcc ? env->CallObjectMethod(rc, getAcc) : nullptr;
    jclass accCls = acc ? env->GetObjectClass(acc) : nullptr;
    jmethodID invoke = accCls ? env->GetMethodID(accCls, JniS(kJ_0224), JniS(kJ_0225)) : nullptr;
    jobject val = invoke ? env->CallObjectMethod(acc, invoke, rec, nullptr) : nullptr;
    if (val || env->ExceptionCheck())
        LogAndClearException(env, JniS(kJ_0470));
    if (rc) env->DeleteLocalRef(rc);
    if (rcCls) env->DeleteLocalRef(rcCls);
    if (acc) env->DeleteLocalRef(acc);
    if (accCls) env->DeleteLocalRef(accCls);
    env->DeleteLocalRef(rcs);
    if (classCls) env->DeleteLocalRef(classCls);
    if (val) {
        ok = true;
        return val;
    }
    return nullptr;
}

static int IntValue(JNIEnv* env, jobject boxed, int fallback) {
    if (!boxed) return fallback;
    jclass c = env->GetObjectClass(boxed);
    jmethodID m = c ? env->GetMethodID(c, JniS(kJ_0226), JniS(kJ_0081)) : nullptr;
    int r = m ? env->CallIntMethod(boxed, m) : fallback;
    if (c) env->DeleteLocalRef(c);
    return r;
}
static long long LongValue(JNIEnv* env, jobject boxed, long long fallback) {
    if (!boxed) return fallback;
    jclass c = env->GetObjectClass(boxed);
    jmethodID m = c ? env->GetMethodID(c, JniS(kJ_0227), JniS(kJ_0092)) : nullptr;
    long long r = m ? env->CallLongMethod(boxed, m) : fallback;
    if (c) env->DeleteLocalRef(c);
    return r;
}
static bool BoolValue(JNIEnv* env, jobject boxed, bool fallback) {
    if (!boxed) return fallback;
    jclass c = env->GetObjectClass(boxed);
    jmethodID m = c ? env->GetMethodID(c, JniS(kJ_0228), JniS(kJ_0089)) : nullptr;
    bool r = m ? (env->CallBooleanMethod(boxed, m) == JNI_TRUE) : fallback;
    if (c) env->DeleteLocalRef(c);
    return r;
}

// v1.1.8.7: Object.toString() 的统一取法。
static std::string ObjToString(JNIEnv* env, jobject o, const char* tag) {
    if (!o)
        return {};
    jclass objCls = env->FindClass("java/lang/Object");
    if (!objCls) {
        LogAndClearException(env, tag);
        return {};
    }
    jmethodID mid = env->GetMethodID(objCls, JniS(kJ_0127), JniS(kJ_0055));
    env->DeleteLocalRef(objCls);
    if (!mid) {
        LogAndClearException(env, tag);
        return {};
    }
    jstring s = (jstring)env->CallObjectMethod(o, mid);
    if (env->ExceptionCheck() || !s) {
        LogAndClearException(env, tag);
        return {};
    }
    std::string out;
    const char* c = env->GetStringUTFChars(s, nullptr);
    if (c) {
        out = c;
        env->ReleaseStringUTFChars(s, c);
    }
    env->DeleteLocalRef(s);
    return out;
}

// ResourceKey → "ns:path"（反射 location()，多候选名；1.21.8 record 组件兜底）
static std::string ResourceKeyString(JNIEnv* env, jobject rk) {
    if (!rk)
        return "minecraft:overworld";
    // 候选方法名：location（mojmap/srg 都试）
    const char* cands[] = {"location", "m_135782_", "m_135778_", "m_135790_"};
    jclass cls = env->GetObjectClass(rk);
    for (const char* cn : cands) {
        jmethodID m = cls ? env->GetMethodID(cls, cn, JniS(kJ_0154)) : nullptr;
        if (!m && env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0471));
        if (m) {
            jobject loc = env->CallObjectMethod(rk, m);
            if (loc) {
                std::string out = ObjToString(env, loc, "login/rk-tostring");
                env->DeleteLocalRef(loc);
                if (cls) env->DeleteLocalRef(cls);
                return out.empty() ? "minecraft:overworld" : out;
            }
            LogAndClearException(env, JniS(kJ_0472));
        }
    }
    // record 组件兜底：ResourceKey = record(parent, location)
    bool ok = false;
    jobject loc = RecordCompValue(env, rk, cls, 1, ok);
    if (ok && loc) {
        std::string out = ObjToString(env, loc, "login/rk-tostring-rec");
        env->DeleteLocalRef(loc);
        if (cls) env->DeleteLocalRef(cls);
        // v1.0.8.7: 此前写死 return "minecraft:overworld",location() 全候选失败时
        // 维度名永远变 overworld，record 兜底算出的 location 被丢弃。这里应返回实际值。
        return out.empty() ? "minecraft:overworld" : out;
    }
    if (cls) env->DeleteLocalRef(cls);
    return "minecraft:overworld";
}

// Holder<DimensionType> → registry id（unwrapKey → registry.getId(key) 或 value）
static int DimensionIdFromKeyName(JNIEnv* env, jobject dimKey) {
    if (!dimKey)
        return 0;
    jclass c = env->GetObjectClass(dimKey);
    if (!c)
        return 0;
    jmethodID locM = env->GetMethodID(c, JniS(kJ_0183), JniS(kJ_0154));
    if (!locM && env->ExceptionCheck()) env->ExceptionClear();
    jobject loc = locM ? env->CallObjectMethod(dimKey, locM) : nullptr;
    if (env->ExceptionCheck()) { env->ExceptionClear(); loc = nullptr; }
    env->DeleteLocalRef(c);
    if (!loc)
        return 0;
    jclass locCls = env->GetObjectClass(loc);
    jmethodID tsM = locCls ? env->GetMethodID(locCls, JniS(kJ_0127), JniS(kJ_0055)) : nullptr;
    if (!tsM && env->ExceptionCheck()) env->ExceptionClear();
    jstring js = tsM ? (jstring)env->CallObjectMethod(loc, tsM) : nullptr;
    if (env->ExceptionCheck()) { env->ExceptionClear(); js = nullptr; }
    std::string s;
    if (js) {
        const char* cs = env->GetStringUTFChars(js, nullptr);
        if (cs) { s = cs; env->ReleaseStringUTFChars(js, cs); }
        env->DeleteLocalRef(js);
    }
    if (locCls) env->DeleteLocalRef(locCls);
    env->DeleteLocalRef(loc);
    if (s.find("the_nether") != std::string::npos) return 1;
    if (s.find("the_end") != std::string::npos) return 2;
    return 0;
}

// v1.2.0.8: 加 stage 输出，定位"签名全对却恒 -1"到底断在哪一步。
// 12-03 那次重写之后日志依旧 id=-1，说明链上某步静默返回 null 且无据可查。
static int HolderRegistryId(JNIEnv* env, jobject holder, jobject frozenRegistryAccess,
                            const char** stage) {
    if (stage) *stage = "holder=null";
    if (!holder)
        return -1;
    if (stage) *stage = "registryAccess=null";
    if (!frozenRegistryAccess)
        return -1;

    jclass holderCls = env->GetObjectClass(holder);
    if (stage) *stage = "holderCls=null";
    if (!holderCls)
        return -1;

    // 1) holder.unwrapKey() -> Optional<ResourceKey>
    jobject rk = nullptr;
    const char* unwrapCands[] = {"unwrapKey", "m_203334_"};
    for (const char* cn : unwrapCands) {
        jmethodID m = env->GetMethodID(holderCls, cn, JniS(kJ_0255));
        if (!m) { if (env->ExceptionCheck()) env->ExceptionClear(); continue; }
        jobject opt = env->CallObjectMethod(holder, m);
        if (env->ExceptionCheck()) { env->ExceptionClear(); opt = nullptr; }
        if (opt) {
            jclass optCls = env->GetObjectClass(opt);
            jmethodID isPresent = optCls ? env->GetMethodID(optCls, JniS(kJ_0229), JniS(kJ_0089)) : nullptr;
            if (!isPresent && env->ExceptionCheck()) env->ExceptionClear();
            jmethodID getM = optCls ? env->GetMethodID(optCls, JniS(kJ_0047), JniS(kJ_0098)) : nullptr;
            if (!getM && env->ExceptionCheck()) env->ExceptionClear();
            if (isPresent && getM && env->CallBooleanMethod(opt, isPresent) == JNI_TRUE) {
                rk = env->CallObjectMethod(opt, getM);
                if (env->ExceptionCheck()) { env->ExceptionClear(); rk = nullptr; }
            }
            if (optCls) env->DeleteLocalRef(optCls);
            env->DeleteLocalRef(opt);
        }
        if (rk) break;
    }
    if (!rk) {
        if (stage) *stage = "unwrapKey:no-key";
        env->DeleteLocalRef(holderCls);
        return -1;
    }

    // 2) rk.registry() -> registry 的 ResourceLocation（如 minecraft:dimension_type）
    jclass rkCls = env->GetObjectClass(rk);
    if (stage) *stage = "rkCls=null";
    jobject regName = nullptr;
    if (rkCls) {
        jmethodID regLocM = env->GetMethodID(rkCls, JniS(kJ_0152),
            JniS(kJ_0154));
        if (!regLocM && env->ExceptionCheck()) env->ExceptionClear();
        if (stage && !regLocM) *stage = "registry():sig-miss";
        if (regLocM) {
            regName = env->CallObjectMethod(rk, regLocM);
            if (env->ExceptionCheck()) { env->ExceptionClear(); regName = nullptr; }
            if (stage && !regName) *stage = "registry():null";
        }
    }

    // 3) ResourceKey.createRegistryKey(regName) -> registry key
    jobject dtKey = nullptr;
    if (regName && rkCls) {
        jmethodID createRegKeyM = env->GetStaticMethodID(rkCls, JniS(kJ_0230),
            JniS(kJ_0231));
        if (!createRegKeyM && env->ExceptionCheck()) env->ExceptionClear();
        if (stage && !createRegKeyM) *stage = "createRegistryKey:sig-miss";
        if (createRegKeyM) {
            dtKey = env->CallStaticObjectMethod(rkCls, createRegKeyM, regName);
            if (env->ExceptionCheck()) { env->ExceptionClear(); dtKey = nullptr; }
            if (stage && !dtKey) *stage = "createRegistryKey:null";
        }
    }

    // 4) registryAccess.lookupOrThrow(registry key) -> Registry
    jobject reg = nullptr;
    if (dtKey) {
        jclass fraCls = env->GetObjectClass(frozenRegistryAccess);
        if (fraCls) {
            const char* lookupCands[] = {"lookupOrThrow", "registryOrThrow", "registry"};
            jmethodID lookupM = nullptr;
            for (const char* cn : lookupCands) {
                lookupM = env->GetMethodID(fraCls, cn,
                    JniS(kJ_0361));
                if (lookupM) break;
                if (env->ExceptionCheck()) env->ExceptionClear();
            }
            if (stage && !lookupM) *stage = "lookupOrThrow:sig-miss";
            if (lookupM) {
                reg = env->CallObjectMethod(frozenRegistryAccess, lookupM, dtKey);
                if (env->ExceptionCheck()) { env->ExceptionClear(); reg = nullptr; }
                if (stage && !reg) *stage = "lookupOrThrow:null";
            }
            env->DeleteLocalRef(fraCls);
        }
    }

    // 5) holder.value() -> DimensionType 实例，再 registry.getId(value)
    int result = -1;
    if (reg) {
        jobject value = nullptr;
        jmethodID valM = env->GetMethodID(holderCls, JniS(kJ_0160), JniS(kJ_0098));
        if (!valM && env->ExceptionCheck()) env->ExceptionClear();
        if (stage && !valM) *stage = "value():sig-miss";
        if (valM) {
            value = env->CallObjectMethod(holder, valM);
            if (env->ExceptionCheck()) { env->ExceptionClear(); value = nullptr; }
            if (stage && !value) *stage = "value():null";
        }
        if (value) {
            jclass regCls = env->GetObjectClass(reg);
            // getId(T) 擦除后是 (Ljava/lang/Object;)I，不是 getId(ResourceKey)
            jmethodID getIdM = regCls ? env->GetMethodID(regCls, JniS(kJ_0232), JniS(kJ_0233)) : nullptr;
            if (!getIdM && env->ExceptionCheck()) env->ExceptionClear();
            if (stage && !getIdM) *stage = "getId():sig-miss";
            if (getIdM) {
                result = env->CallIntMethod(reg, getIdM, value);
                if (env->ExceptionCheck()) { env->ExceptionClear(); result = -1; }
            }
            if (regCls) env->DeleteLocalRef(regCls);
            env->DeleteLocalRef(value);
        }
        env->DeleteLocalRef(reg);
    }

    if (dtKey)    env->DeleteLocalRef(dtKey);
    if (regName)  env->DeleteLocalRef(regName);
    if (rkCls)    env->DeleteLocalRef(rkCls);
    env->DeleteLocalRef(rk);
    env->DeleteLocalRef(holderCls);
    if (stage && result >= 0) *stage = "ok";
    return result;
}

// 手工构造原版 1.21.8 ClientboundLoginPacket 字节并直接写入 B channel
static bool WriteLoginPacketRaw(JNIEnv* env, jobject channel, jobject packet, jobject frozenRegistryAccess) {
    // v1.2.0.9: 调用方一直硬编码 nullptr，导致 HolderRegistryId 首行直接 -1。
    // 这里回退到 captureNow 存下的那份 registryAccess。
    if (!frozenRegistryAccess)
        frozenRegistryAccess = LoadFrozenRegistryAccess();
    RawByteWriter w;
    jclass loginCls = env->GetObjectClass(packet);
    bool ok = false;
    jobject v0 = RecordCompValue(env, packet, loginCls, 0, ok);      // playerId
    jobject v1 = RecordCompValue(env, packet, loginCls, 1, ok);      // hardcore
    jobject v2 = RecordCompValue(env, packet, loginCls, 2, ok);      // worldNames
    jobject v3 = RecordCompValue(env, packet, loginCls, 3, ok);      // maxPlayers
    jobject v4 = RecordCompValue(env, packet, loginCls, 4, ok);      // viewDistance
    jobject v5 = RecordCompValue(env, packet, loginCls, 5, ok);      // simulationDistance
    jobject v6 = RecordCompValue(env, packet, loginCls, 6, ok);      // reducedDebugInfo
    jobject v7 = RecordCompValue(env, packet, loginCls, 7, ok);      // enableRespawnScreen
    jobject v8 = RecordCompValue(env, packet, loginCls, 8, ok);      // doLimitedCrafting
    jobject spawnInfo = RecordCompValue(env, packet, loginCls, 9, ok); // CommonPlayerSpawnInfo
    jobject v10 = RecordCompValue(env, packet, loginCls, 10, ok);    // enforcesSecureChat
    if (!spawnInfo) {
        LogText(logtext::LT_LOGIN_15);
        // v1.0.3.0 (M2): 原死代码 `for i<11 DeleteLocalRef(nullptr)` 无效且不释放
        // 已创建的 v0-v10 localref；改为真实清理，避免失败路径泄漏。
        env->DeleteLocalRef(v0); env->DeleteLocalRef(v1); env->DeleteLocalRef(v2);
        env->DeleteLocalRef(v3); env->DeleteLocalRef(v4); env->DeleteLocalRef(v5);
        env->DeleteLocalRef(v6); env->DeleteLocalRef(v7); env->DeleteLocalRef(v8);
        env->DeleteLocalRef(v10);
        env->DeleteLocalRef(loginCls);
        return false;
    }
    jclass spawnCls = env->GetObjectClass(spawnInfo);
    jobject s0 = RecordCompValue(env, spawnInfo, spawnCls, 0, ok);   // dimensionType Holder
    jobject s1 = RecordCompValue(env, spawnInfo, spawnCls, 1, ok);   // dimension ResourceKey
    jobject s2 = RecordCompValue(env, spawnInfo, spawnCls, 2, ok);   // seed long
    jobject s3 = RecordCompValue(env, spawnInfo, spawnCls, 3, ok);   // gameType
    jobject s4 = RecordCompValue(env, spawnInfo, spawnCls, 4, ok);   // previousGameType
    jobject s5 = RecordCompValue(env, spawnInfo, spawnCls, 5, ok);   // isDebug
    jobject s6 = RecordCompValue(env, spawnInfo, spawnCls, 6, ok);   // isFlat
    jobject s7 = RecordCompValue(env, spawnInfo, spawnCls, 7, ok);   // lastDeathLocation Optional<BlockPos>
    jobject s8 = RecordCompValue(env, spawnInfo, spawnCls, 8, ok);   // portalCooldown
    jobject s9 = RecordCompValue(env, spawnInfo, spawnCls, 9, ok);   // seaLevel

    // --- 序列化 ---
    // v1.1.7.5: B 侧 Via 按 772 解析，login 包 ID = 0x2B（0x30 是 1.21.11 的 login，
    // 在 772 里是 move_minecart，之前整包被当矿车包吞掉，B 从未建 ClientLevel）。
    w.vint(0x2B);
    w.i32(IntValue(env, v0, 0));
    w.z(BoolValue(env, v1, false));
    // worldNames Set<ResourceKey<String>>
    {
        jclass collCls = env->FindClass("java/util/Collection");
        jmethodID toArrayM = collCls ? env->GetMethodID(collCls, JniS(kJ_0131), JniS(kJ_0134)) : nullptr;
        jobjectArray arr = (v2 && toArrayM) ? (jobjectArray)env->CallObjectMethod(v2, toArrayM) : nullptr;
        int n = arr ? env->GetArrayLength(arr) : 0;
        w.vint(n);
        for (int i = 0; i < n; ++i) {
            jobject item = arr ? env->GetObjectArrayElement(arr, i) : nullptr;
            w.str(ResourceKeyString(env, item));
            if (item) env->DeleteLocalRef(item);
        }
        if (arr) env->DeleteLocalRef(arr);
        if (collCls) env->DeleteLocalRef(collCls);
    }
    w.vint(IntValue(env, v3, 1));
    w.vint(IntValue(env, v4, 12));
    w.vint(IntValue(env, v5, 12));
    w.z(BoolValue(env, v6, false));
    w.z(BoolValue(env, v7, true));
    w.z(BoolValue(env, v8, false));
    // CommonPlayerSpawnInfo
    {
        const char* dimStage = "unknown";
        int dimTypeId = HolderRegistryId(env, s0, frozenRegistryAccess, &dimStage);
        // v1.2.0.8: 取不到不再一律写 0（overworld）。先按维度名兜底原版三维度，
        // 真实注册表 id 仍然优先。
        if (dimTypeId < 0)
            dimTypeId = DimensionIdFromKeyName(env, s1);
        LogText(logtext::LT_LOGIN_22, dimTypeId, dimStage);
        w.vint(dimTypeId >= 0 ? dimTypeId : 0); // holder registry id（拿不到就 0=overworld）
        w.str(ResourceKeyString(env, s1));
        w.i64(LongValue(env, s2, 0));
        jclass gameTypeCls = s3 ? env->GetObjectClass(s3) : nullptr;
        jmethodID ordinalM = gameTypeCls ? env->GetMethodID(gameTypeCls, JniS(kJ_0234), JniS(kJ_0081)) : nullptr;
        int gt = ordinalM ? env->CallIntMethod(s3, ordinalM) : 0;
        int pgt = 255; // v1.1.7.5: 772 的 previousGamemode 是 u8，无上一模式 = 255
        if (s4) {
            jclass pgtCls = env->GetObjectClass(s4);
            jmethodID pgtOrd = pgtCls ? env->GetMethodID(pgtCls, JniS(kJ_0234), JniS(kJ_0081)) : nullptr;
            pgt = pgtOrd ? env->CallIntMethod(s4, pgtOrd) : 255;
            if (pgtCls) env->DeleteLocalRef(pgtCls);
        }
        if (gameTypeCls) env->DeleteLocalRef(gameTypeCls);
        w.u8(gt);   // 772: gamemode 是 i8 单字节，不是 VarInt
        w.u8(pgt);  // 772: previousGamemode 是 u8 单字节
        w.z(BoolValue(env, s5, false));
        w.z(BoolValue(env, s6, false));
        // lastDeathLocation：772 是 option<container{dimensionName string, location position(i64 packed)}>。
        // 之前按 option<BlockPos>(bool + x,y,z VarInt) 写，只在有死亡点时才错（本次为 false 恰好等价）。
        if (s7) {
            jclass optCls = env->GetObjectClass(s7);
            jmethodID isPresentM = optCls ? env->GetMethodID(optCls, JniS(kJ_0229), JniS(kJ_0089)) : nullptr;
            bool present = isPresentM && env->CallBooleanMethod(s7, isPresentM) == JNI_TRUE;
            w.z(present);
            if (present) {
                jmethodID getM = optCls ? env->GetMethodID(optCls, JniS(kJ_0047), JniS(kJ_0098)) : nullptr;
                jobject pos = getM ? env->CallObjectMethod(s7, getM) : nullptr;
                if (pos) {
                    jclass posCls = env->GetObjectClass(pos);
                    // v1.0.8.6: x/y/z 统一候选名链 + null 兜底。此前 y/z 只查
                    auto findInt = [&](const char* mojmap, const char* srg1, const char* srg2) -> jmethodID {
                        if (!posCls) return nullptr;
                        jmethodID m = env->GetMethodID(posCls, mojmap, JniS(kJ_0081));
                        if (!m && env->ExceptionCheck()) env->ExceptionClear();
                        if (!m) { m = env->GetMethodID(posCls, srg1, JniS(kJ_0081)); if (env->ExceptionCheck()) env->ExceptionClear(); }
                        if (!m) { m = env->GetMethodID(posCls, srg2, JniS(kJ_0081)); if (env->ExceptionCheck()) env->ExceptionClear(); }
                        return m;
                    };
                    jmethodID xm = findInt("getX", "m_123341_", "m_121984_");
                    jmethodID ym = findInt("getY", "m_123342_", "m_123343_");
                    jmethodID zm = findInt("getZ", "m_123344_", "m_123345_");
                    int dx = xm ? env->CallIntMethod(pos, xm) : 0;
                    int dy = ym ? env->CallIntMethod(pos, ym) : 0;
                    int dz = zm ? env->CallIntMethod(pos, zm) : 0;
                    w.str(ResourceKeyString(env, s1)); // death 维度名（取当前 spawn 维度）
                    long long packed = ((long long)(dx & 0x3FFFFFF) << 38) |
                                       ((long long)(dz & 0x3FFFFFF) << 12) |
                                       (long long)(dy & 0xFFF);
                    w.i64(packed);
                    if (posCls) env->DeleteLocalRef(posCls);
                    env->DeleteLocalRef(pos);
                } else {
                    w.str(ResourceKeyString(env, s1));
                    w.i64(0);
                }
                LogAndClearException(env, JniS(kJ_0473));
            }
            if (optCls) env->DeleteLocalRef(optCls);
        } else {
            w.z(false);
        }
        w.vint(IntValue(env, s8, 0));   // portalCooldown
        // v1.2.0.0: seaLevel 不是 1.21.9 才加的，1.21.2 起就有。javap 1.21.11 实测
        w.vint(IntValue(env, s9, 0));
    }
    w.z(BoolValue(env, v10, false));

    // v1.0.4.4: hex dump LoginPacket 完整字节，用于对比 1.21.9 协议找错位点。
    {
        char hex[4096];
        int pos = 0;
        int n = (int)w.b.size();
        for (int i = 0; i < n && pos < (int)sizeof(hex) - 4; ++i) {
            pos += wsprintfA(hex + pos, "%02X ", w.b[i]);
            // v1.2.0.13: 原来在段末写 '\n' 再交给 LogText，日志函数自己会补换行，
            // 结果每 32 字节段后多出一个空行（日志里 520 行空行的来源）。段尾只收尾不打换行。
            if ((i & 31) == 31) { hex[pos] = 0; LogText(logtext::LT_LOGIN_16, hex); pos = 0; }
        }
        if (pos > 0) { hex[pos] = 0; LogText(logtext::LT_LOGIN_16, hex); }
        LogText(logtext::LT_LOGIN_17, n);
    }

    // --- 写原始 ByteBuf ---
    // 网易 1.21.8 混淆/strip 了 io.netty.buffer.Unpooled（NoClassDefFoundError），
    // 优先用 B channel 自带的 allocator 分配 ByteBuf，逐级 fallback。
    jbyteArray arr = env->NewByteArray((jsize)w.b.size());
    env->SetByteArrayRegion(arr, 0, (jsize)w.b.size(), (jbyte*)w.b.data());
    jobject byteBuf = nullptr;
    jclass chCls = env->GetObjectClass(channel);
    // ① channel.alloc().buffer(len)
    jmethodID allocM = chCls ? env->GetMethodID(chCls, JniS(kJ_0235), JniS(kJ_0236)) : nullptr;
    if (allocM && !env->ExceptionCheck()) {
        jobject alloc = env->CallObjectMethod(channel, allocM);
        if (alloc) {
            jclass allocCls = env->GetObjectClass(alloc);
            jmethodID bufferM = allocCls ? env->GetMethodID(allocCls, JniS(kJ_0068), JniS(kJ_0065)) : nullptr;
            if (bufferM && !env->ExceptionCheck()) {
                byteBuf = env->CallObjectMethod(alloc, bufferM, (jint)w.b.size());
                if (byteBuf) {
                    jclass bufCls = env->GetObjectClass(byteBuf);
                    jmethodID wbM = bufCls ? env->GetMethodID(bufCls, JniS(kJ_0085), JniS(kJ_0237)) : nullptr;
                    if (wbM && !env->ExceptionCheck())
                        env->CallObjectMethod(byteBuf, wbM, arr);
                    if (bufCls) env->DeleteLocalRef(bufCls);
                }
            }
            LogAndClearException(env, JniS(kJ_0474));
            if (allocCls) env->DeleteLocalRef(allocCls);
            env->DeleteLocalRef(alloc);
        } else {
            LogAndClearException(env, JniS(kJ_0475));
        }
    } else {
        LogAndClearException(env, JniS(kJ_0476));
    }
    // ② fallback: UnpooledByteBufAllocator.DEFAULT / PooledByteBufAllocator.DEFAULT / Unpooled
    if (!byteBuf) {
        // 2026-12-03: 这三个候选原来写成点号名，FindClass 规范要斜杠名，
        // 导致整级 fallback 恒失败（第一级 channel.alloc 才是唯一有效路径）。
        const char* allocClsCands[] = {
            "io/netty/buffer/UnpooledByteBufAllocator",
            "io/netty/buffer/PooledByteBufAllocator",
            "io/netty/buffer/Unpooled"
        };
        const char* instFlds[] = { "DEFAULT", "DEFAULT", "wrappedBuffer" };
        bool isMethod = false;
        for (int i = 0; i < 3 && !byteBuf; ++i) {
            jclass c = env->FindClass(allocClsCands[i]);
            if (!c) {
                LogAndClearException(env, JniS(kJ_0477));
                continue;
            }
            if (i < 2) {
                jfieldID f = env->GetStaticFieldID(c, instFlds[i], "Lio/netty/buffer/ByteBufAllocator;");
                if (f && !env->ExceptionCheck()) {
                    jobject alloc = env->GetStaticObjectField(c, f);
                    if (alloc) {
                        jclass ac = env->GetObjectClass(alloc);
                        jmethodID bm = ac ? env->GetMethodID(ac, JniS(kJ_0068), JniS(kJ_0065)) : nullptr;
                        if (bm && !env->ExceptionCheck()) {
                            byteBuf = env->CallObjectMethod(alloc, bm, (jint)w.b.size());
                            if (byteBuf) {
                                jclass bc = env->GetObjectClass(byteBuf);
                                jmethodID wbm = bc ? env->GetMethodID(bc, JniS(kJ_0085), JniS(kJ_0237)) : nullptr;
                                if (wbm && !env->ExceptionCheck())
                                    env->CallObjectMethod(byteBuf, wbm, arr);
                                if (bc) env->DeleteLocalRef(bc);
                            }
                        }
                        LogAndClearException(env, JniS(kJ_0478));
                        if (ac) env->DeleteLocalRef(ac);
                        env->DeleteLocalRef(alloc);
                    }
                } else {
                    LogAndClearException(env, JniS(kJ_0479));
                }
            } else {
                jmethodID m = env->GetStaticMethodID(c, instFlds[i], JniS(kJ_0237));
                if (m && !env->ExceptionCheck()) {
                    byteBuf = env->CallStaticObjectMethod(c, m, arr);
                } else {
                    LogAndClearException(env, JniS(kJ_0480));
                }
            }
            env->DeleteLocalRef(c);
        }
    }
    if (!byteBuf) {
        LogText(logtext::LT_LOGIN_18);
        LogAndClearException(env, JniS(kJ_0481));
        if (arr) env->DeleteLocalRef(arr);
        if (chCls) env->DeleteLocalRef(chCls);
        jobject vals[] = {v0,v1,v2,v3,v4,v5,v6,v7,v8,v10,spawnInfo,s0,s1,s2,s3,s4,s5,s6,s7,s8,s9};
        for (auto vv : vals) if (vv) env->DeleteLocalRef(vv);
        if (loginCls) env->DeleteLocalRef(loginCls);
        if (spawnCls) env->DeleteLocalRef(spawnCls);
        return false;
    }
    jmethodID wafM = chCls ? env->GetMethodID(chCls, JniS(kJ_0024), JniS(kJ_0025)) : nullptr;
    if (wafM)
        env->CallObjectMethod(channel, wafM, byteBuf);
    bool failed = env->ExceptionCheck();
    LogAndClearException(env, JniS(kJ_0482));
    LogText(logtext::LT_LOGIN_19, (int)w.b.size());
    if (chCls) env->DeleteLocalRef(chCls);
    if (byteBuf) env->DeleteLocalRef(byteBuf);
    if (arr) env->DeleteLocalRef(arr);
    // 清理
    jobject vals[] = {v0,v1,v2,v3,v4,v5,v6,v7,v8,v10,spawnInfo,s0,s1,s2,s3,s4,s5,s6,s7,s8,s9};
    for (auto vv : vals) if (vv) env->DeleteLocalRef(vv);
    if (loginCls) env->DeleteLocalRef(loginCls);
    if (spawnCls) env->DeleteLocalRef(spawnCls);
    return !failed;
}

// ---------------- v1.1.7.6: 原版 772 position 原始写包 ----------------
static jobject NewFilledByteBuf(JNIEnv* env, jobject channel, const std::vector<uint8_t>& bytes) {
    jbyteArray arr = env->NewByteArray((jsize)bytes.size());
    if (!arr) return nullptr;
    env->SetByteArrayRegion(arr, 0, (jsize)bytes.size(), (jbyte*)bytes.data());
    jobject buf = nullptr;
    const jsize n = (jsize)bytes.size();
    jclass chCls = channel ? env->GetObjectClass(channel) : nullptr;
    if (chCls) {
        jmethodID allocM = env->GetMethodID(chCls, JniS(kJ_0235), JniS(kJ_0236));
        if (allocM && !env->ExceptionCheck()) {
            jobject alloc = env->CallObjectMethod(channel, allocM);
            if (alloc) {
                jclass ac = env->GetObjectClass(alloc);
                jmethodID bm = ac ? env->GetMethodID(ac, JniS(kJ_0068), JniS(kJ_0065)) : nullptr;
                if (bm && !env->ExceptionCheck()) {
                    buf = env->CallObjectMethod(alloc, bm, n);
                    if (buf) {
                        jclass bc = env->GetObjectClass(buf);
                        jmethodID wbm = bc ? env->GetMethodID(bc, JniS(kJ_0085), JniS(kJ_0237)) : nullptr;
                        if (wbm && !env->ExceptionCheck())
                            env->CallObjectMethod(buf, wbm, arr);
                        if (bc) env->DeleteLocalRef(bc);
                    }
                }
                env->ExceptionClear();
                if (ac) env->DeleteLocalRef(ac);
                env->DeleteLocalRef(alloc);
            }
        }
        env->ExceptionClear();
        env->DeleteLocalRef(chCls);
    }
    for (int i = 0; i < 2 && !buf; ++i) {
        // 2026-12-03: 同上，FindClass 要斜杠名。
        const char* clsName = i == 0 ? "io/netty/buffer/UnpooledByteBufAllocator" : "io/netty/buffer/PooledByteBufAllocator";
        jclass c = env->FindClass(clsName);
        if (!c) { env->ExceptionClear(); continue; }
        jfieldID f = env->GetStaticFieldID(c, JniS(kJ_0238), JniS(kJ_0239));
        if (f && !env->ExceptionCheck()) {
            jobject alloc = env->GetStaticObjectField(c, f);
            if (alloc) {
                jclass ac = env->GetObjectClass(alloc);
                jmethodID bm = ac ? env->GetMethodID(ac, JniS(kJ_0068), JniS(kJ_0065)) : nullptr;
                if (bm && !env->ExceptionCheck()) {
                    buf = env->CallObjectMethod(alloc, bm, n);
                    if (buf) {
                        jclass bc = env->GetObjectClass(buf);
                        jmethodID wbm = bc ? env->GetMethodID(bc, JniS(kJ_0085), JniS(kJ_0237)) : nullptr;
                        if (wbm && !env->ExceptionCheck())
                            env->CallObjectMethod(buf, wbm, arr);
                        if (bc) env->DeleteLocalRef(bc);
                    }
                }
                env->ExceptionClear();
                if (ac) env->DeleteLocalRef(ac);
                env->DeleteLocalRef(alloc);
            }
        }
        env->ExceptionClear();
        env->DeleteLocalRef(c);
    }
    if (!buf) {
        // 2026-12-03: FindClass 要斜杠名，原来传点号名必失败（Netty 由 system
        // classloader 加载，斜杠名在原生线程也能找到）。
        jclass u = env->FindClass("io/netty/buffer/Unpooled");
        jmethodID m = u ? env->GetStaticMethodID(u, JniS(kJ_0240), JniS(kJ_0237)) : nullptr;
        if (m && !env->ExceptionCheck())
            buf = env->CallStaticObjectMethod(u, m, arr);
        env->ExceptionClear();
        if (u) env->DeleteLocalRef(u);
    }
    env->DeleteLocalRef(arr);
    return buf;
}

bool WritePositionPacketRaw(JNIEnv* env, jobject channel, jdouble x, jdouble y, jdouble z,
                            jfloat yaw, jfloat pitch, jint teleportId, jmethodID wafMid) {
    if (!channel || !wafMid) {
        LogText(logtext::LT_LOGIN_18);
        return false;
    }
    RawByteWriter w;
    w.vint(0x41);          // 772 clientbound/minecraft:position
    w.vint(teleportId);    // handoff 里固定的 -2147483647（VarInt 5 字节）
    w.f64(x); w.f64(y); w.f64(z);
    w.f64(0.0); w.f64(0.0); w.f64(0.0);   // dx,dy,dz
    w.f32(yaw); w.f32(pitch);
    // v1.1.7.7: flags 是 PositionUpdateRelatives（u32 位域，4 字节），不是 1 字节。
    // 772/774 都是 u32；写成 1 字节会让 B 在 offset 62 处读 4 字节越界（短包）。
    w.i32(0);              // flags：全部绝对量
    jobject buf = NewFilledByteBuf(env, channel, w.b);
    if (!buf) {
        LogText(logtext::LT_LOGIN_18);
        return false;
    }
    jclass chCls = env->GetObjectClass(channel);
    jobject future = env->CallObjectMethod(channel, wafMid, buf);
    bool failed = env->ExceptionCheck();
    LogAndClearException(env, JniS(kJ_0483));
    // v1.3.1.13 诊断：写入结果必须落地，否则"日志说写了、B 端没收到"没法区分。
    // -1=没有 future 2=排队中 1=成功 0=失败
    int st = -1;
    if (future) {
        jclass fc = env->GetObjectClass(future);
        jmethodID isDoneM = fc ? env->GetMethodID(fc, JniS(kJ_0365), JniS(kJ_0089)) : nullptr;
        jmethodID isSuccM = fc ? env->GetMethodID(fc, JniS(kJ_0137), JniS(kJ_0089)) : nullptr;
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (!isDoneM || !isSuccM) {
            st = -2;
        } else if (!env->CallBooleanMethod(future, isDoneM)) {
            st = 2;
        } else {
            st = env->CallBooleanMethod(future, isSuccM) ? 1 : 0;
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (fc) env->DeleteLocalRef(fc);
        env->DeleteLocalRef(future);
    }
    if (chCls) env->DeleteLocalRef(chCls);
    env->DeleteLocalRef(buf);
    LogText(logtext::LT_MID_LOGIN_23, st, (int)teleportId);
    LogText(logtext::LT_LOGIN_20, (int)w.b.size(), (int)teleportId, x, y, z);
    return !failed;
}

// ---------------- v1.1.8.0: 772 game_state_change 原始写包 ----------------
bool WriteLevelChunksLoadStartRaw(JNIEnv* env, jobject channel, jmethodID wafMid) {
    if (!channel || !wafMid) {
        LogText(logtext::LT_LOGIN_18);
        return false;
    }
    RawByteWriter w;
    w.vint(0x22);      // 772 clientbound/minecraft:game_state_change
    w.u8(13);          // level_chunks_load_start（774 经 Via 翻到 0x26，body 同构）
    w.f32(0.0f);       // gameMode：该 reason 下客户端不读，占位
    jobject buf = NewFilledByteBuf(env, channel, w.b);
    if (!buf) {
        LogText(logtext::LT_LOGIN_18);
        return false;
    }
    jclass chCls = env->GetObjectClass(channel);
    env->CallObjectMethod(channel, wafMid, buf);
    bool failed = env->ExceptionCheck();
    LogAndClearException(env, JniS(kJ_0484));
    if (chCls) env->DeleteLocalRef(chCls);
    env->DeleteLocalRef(buf);
    LogText(logtext::LT_LOGIN_21, (int)w.b.size());
    return !failed;
}

bool WriteSnapshotPacket(JNIEnv* env, jobject channel, jobject packet) {
    try {
        // v1.0.1.7: ClientboundLoginPacket 走手工原版字节（绕过网易 codec 注册表）
        {
            jclass packetCls = env->GetObjectClass(packet);
            jclass classCls = env->FindClass("java/lang/Class");
            jmethodID getName = classCls ? env->GetMethodID(classCls, JniS(kJ_0054), JniS(kJ_0055)) : nullptr;
            jstring name = getName ? (jstring)env->CallObjectMethod(packetCls, getName) : nullptr;
            if (name) {
                const char* cn = env->GetStringUTFChars(name, nullptr);
                bool isLogin = cn && strstr(cn, "ClientboundLoginPacket") != nullptr;
                if (isLogin) {
                    env->ReleaseStringUTFChars(name, cn);
                    if (name) env->DeleteLocalRef(name);
                    if (classCls) env->DeleteLocalRef(classCls);
                    if (packetCls) env->DeleteLocalRef(packetCls);
                    return WriteLoginPacketRaw(env, channel, packet, nullptr);
                }
                env->ReleaseStringUTFChars(name, cn);
            }
            if (name) env->DeleteLocalRef(name);
            if (classCls) env->DeleteLocalRef(classCls);
            if (packetCls) env->DeleteLocalRef(packetCls);
            LogAndClearException(env, JniS(kJ_0485));
        }
        SnapshotLocalFrame frame(env);
        SnapshotJni j(env, snapshotLoader);
        jobject future = j.object(channel, JniS(kJ_0362), JniS(kJ_0205), JniS(kJ_0205), JniS(kJ_0025), packet);
        jclass listener = j.type("io.netty.channel.ChannelFutureListener");
        auto field = env->GetStaticFieldID(listener, JniS(kJ_0241), JniS(kJ_0242));
        j.check();
        jobject close = env->GetStaticObjectField(listener, field);
        j.object(future, "io.netty.channel.ChannelFuture", "addListener", "addListener",
            JniS(kJ_0363), close);
        if (j.boolean(future, JniS(kJ_0364), JniS(kJ_0365), JniS(kJ_0365), JniS(kJ_0089)) &&
            !j.boolean(future, JniS(kJ_0364), JniS(kJ_0137), JniS(kJ_0137), JniS(kJ_0089))) {
            // v1.0.1.4: 打真实失败原因（future.cause），并正确取包类名
            // （GetMethodID 必须用 java/lang/Class 找 getName，直接对包类找
            // 会因 ClientboundLoginPacket 无 getName() 制造 NoSuchMethodError）。
            jobject cause = nullptr;
            jclass futCls = env->GetObjectClass(future);
            if (futCls) {
                jmethodID causeMid = env->GetMethodID(futCls, JniS(kJ_0243), JniS(kJ_0244));
                if (causeMid && !env->ExceptionCheck())
                    cause = env->CallObjectMethod(future, causeMid);
                env->DeleteLocalRef(futCls);
            }
            if (cause) {
                jclass thCls = env->FindClass("java/lang/Throwable");
                jmethodID toStr = thCls ? env->GetMethodID(thCls, JniS(kJ_0127), JniS(kJ_0055)) : nullptr;
                jstring js = toStr ? (jstring)env->CallObjectMethod(cause, toStr) : nullptr;
                if (js) {
                    const char* c = env->GetStringUTFChars(js, nullptr);
                    LogText(logtext::LT_SNAPSHOT_40, c ? c : "?");
                    if (c)
                        env->ReleaseStringUTFChars(js, c);
                    env->DeleteLocalRef(js);
                }
                env->DeleteLocalRef(cause);
            } else {
                jclass cls = env->GetObjectClass(packet);
                if (cls) {
                    jclass classCls = env->FindClass("java/lang/Class");
                    jmethodID getName = classCls ? env->GetMethodID(classCls, JniS(kJ_0054), JniS(kJ_0055)) : nullptr;
                    jstring name = getName ? (jstring)env->CallObjectMethod(cls, getName) : nullptr;
                    if (name) {
                        const char* cname = env->GetStringUTFChars(name, nullptr);
                        LogText(logtext::LT_SNAPSHOT_41, cname ? cname : "?");
                        if (cname)
                            env->ReleaseStringUTFChars(name, cname);
                        env->DeleteLocalRef(name);
                    }
                    if (classCls)
                        env->DeleteLocalRef(classCls);
                    env->DeleteLocalRef(cls);
                }
            }
            LogAndClearException(env, JniS(kJ_0486));
            return false;
        }
        return true;
    } catch (const std::exception& e) { LogText(logtext::LT_SNAPSHOT_41, e.what()); LogAndClearException(env, JniS(kJ_0486)); return false; }
    catch (...) { LogText(logtext::LT_SNAPSHOT_42); LogAndClearException(env, JniS(kJ_0486)); return false; }
}

