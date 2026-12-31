#pragma once

#include "proxy.h"
#include <mutex>

// Controller thread: startup, cancellation, and retryable cleanup.
bool InstallBServer(JNIEnv* env);
void BServer_RequestStop();
bool StopBServer(JNIEnv* env);
void BServer_CheckLoginTimeout(JNIEnv* env);

// Connection hook: select A's remote connection, or discover an existing one.
void BServer_SetTargetConnection(JNIEnv* env, jobject connection);
enum class LiveConnectionState { NotConnected, Captured, Failed };
LiveConnectionState BServer_TryCaptureLiveConnection(JNIEnv* env);

// Relay: serialize snapshot boundaries with downstream packet dispatch.
bool BServer_IsBActive();
std::recursive_mutex& BServer_DispatchMutex();
void BServer_ForwardToB(JNIEnv* env, jobject packet);

// 1.3.6.9: A 端曾经收到的 add_entity 原始包缓存一份，B 进世界时重放。
// A 已经站在世界里的实体，S 不会再发 add_entity；不补发 B 就一个实体都看不到。
void BServer_ReplayAddEntities(JNIEnv* env, jobject ch);

// Pre-connection injection: wait for B before allowing A to join the server.
bool BServer_IsLoginIntention(JNIEnv* env, jobject packet);
bool BServer_WaitForBConnected(int timeoutMs);
bool BServer_BlockAMainThreadUntilBConnected(JNIEnv* env);

// ---- [merged] login_handoff.h ----
#include <atomic>
#include <chrono>

// Accessed under the packet-dispatch lock. The deadline is checked by the controller.
// state_ 为原子：beginSnapshot 的锁降级路径会在 dispatchMutex 外读 state()，
// 普通 enum 属数据竞争（UB）；原子化后单写者/多读者语义透明。
class LoginHandoff {
public:
    static constexpr int teleportId = -2147483647;
    enum class State { Idle, Capturing, AwaitingAck, Active, Failed };
    using Clock = std::chrono::steady_clock;

    void reset() { state_.store(State::Idle, std::memory_order_relaxed); }
    void begin(Clock::time_point now = Clock::now()) {
        state_.store(State::Capturing, std::memory_order_relaxed);
        deadline_ = now + std::chrono::seconds(20);
    }
    bool snapshotSent() {
        if (state_.load(std::memory_order_relaxed) != State::Capturing) return false;
        state_.store(State::AwaitingAck, std::memory_order_relaxed);
        return true;
    }
    bool acknowledge(int id) {
        if (id != teleportId) return false;
        State s = state_.load(std::memory_order_relaxed);
        if (s == State::AwaitingAck) state_.store(State::Active, std::memory_order_relaxed);
        return true;
    }
    bool expired(Clock::time_point now = Clock::now()) const {
        State s = state_.load(std::memory_order_acquire);
        return (s == State::Capturing || s == State::AwaitingAck) && now >= deadline_;
    }
    void fail() { state_.store(State::Failed, std::memory_order_relaxed); }
    State state() const { return state_.load(std::memory_order_acquire); }

private:
    std::atomic<State> state_{State::Idle};
    Clock::time_point deadline_{};
};

// ---- [merged] team_state.h ----
#include <algorithm>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

// Models the scoreboard sent to B, not A's asynchronously updated scoreboard.
class TeamState {
  public:
    using Name = std::u16string;
    struct Update {
        bool send = false;
        std::vector<Name> players;
    };

    Update apply(const Name& team, int method, const std::vector<Name>& players, const Name& a, const Name& b) {
        Update result;
        if (method < 0 || method > 4 || (method != 0 && !teams_.count(team)))
            return result;
        result.send = true;
        if (method == 0)
            teams_.insert(team);
        if (method == 1) {
            teams_.erase(team);
            for (auto it = members_.begin(); it != members_.end();) {
                if (it->second == team)
                    it = members_.erase(it);
                else
                    ++it;
            }
            return result;
        }
        if (method == 2)
            return result;

        auto candidates = players;
        if (!a.empty() && !b.empty() && a != b) {
            // B's local identity follows A, even if the remote roster contains B's name.
            candidates.erase(std::remove(candidates.begin(), candidates.end(), b), candidates.end());
            if (std::find(players.begin(), players.end(), a) != players.end())
                candidates.push_back(b);
        }
        std::unordered_set<Name> seen;
        for (const auto& player : candidates) {
            if (!seen.insert(player).second)
                continue;
            auto member = members_.find(player);
            if (method == 4) {
                if (member == members_.end() || member->second != team)
                    continue;
                members_.erase(member);
            } else {
                members_[player] = team;
            }
            result.players.push_back(player);
        }
        if ((method == 3 || method == 4) && result.players.empty())
            result.send = false;
        return result;
    }

  private:
    std::unordered_set<Name> teams_;
    std::unordered_map<Name, Name> members_;
};

// ---- [merged] internal.h：原私有接口头，现已并入本文件 ----
#include "../jni/jni_strings.h"
#include "jvm/jvm_api.h"
#include <chrono>
#include <cstdio>
#include <cstring>
#include <string>

// v1.0.8.2: 读取注入器写入的 %APPDATA%\TwinProxy\paths.ini 的 project_root
//（反射 DLL 拿不到自身磁盘路径；web 面板日志路径依赖此定位）
bool GetProjectRoot(char* out, size_t cap);

namespace proxy_server {

bool ensureBPlayProtocols(JNIEnv* env);
void switchBProtocol(JNIEnv* env, jobject channel, jobject decoderProto, jobject encoderProto);
bool defineInitClass(JNIEnv* env, jobject mcLoader);
bool defineHandlerClass(JNIEnv* env, jobject mcLoader);
bool defineMainGateClass(JNIEnv* env, jobject mcLoader);
bool startLanAnnouncement(JNIEnv* env, jobject mcLoader);
bool bindServer(JNIEnv* env, jobject mcLoader);
std::u16string currentServerMotd(JNIEnv* env);
bool refreshMidSessionRefs(JNIEnv* env, jobject mcLoader);
bool cacheJavaRefs(JNIEnv* env, jobject mcLoader);
void clearPendingPackets(JNIEnv* env);
void closeARemoteConnection(JNIEnv* env);
bool uuidToBytes(JNIEnv* env, jobject uuid, unsigned char out[16]);
void completeLogin(JNIEnv* env, jobject hello);
void finishBLogin(JNIEnv* env, jobject ch);
void sendSelfInfoToB(JNIEnv* env, jobject offlineUuid, jstring name);
bool reconstructAndSendLoginToB(JNIEnv* env, jobject ch);
void writeToB(JNIEnv* env, jobject packet);
bool prepareTeamPacket(JNIEnv* env, jobject packet, jobject& output);
void handleClientPacket(JNIEnv* env, jobject ctx, jobject msg);
void writeClientPacket(JNIEnv* env, jobject ch, jobject packet);
void mirrorPlayerInfoUpdateToB(JNIEnv* env, jobject ch, jobject packet);
bool forwardBundleExpanded(JNIEnv* env, jobject ch, jobject packet);
void routeToA(JNIEnv* env, jobject packet);
// 1.21.8: build B's CONFIGURATION registry data from A's live RegistryAccess
// (RegistrySynchronization.packRegistries) and stream every packet to B.
// Returns the number of registry packets written, or -1 on failure.
int StreamRegistryDataToB(JNIEnv* env, jobject ch);

} // namespace proxy_server

// ---- [merged] bindings.h ----
#include "proxy.h"

namespace proxy_server {

// Global JNI references and IDs are retained for the resident DLL's lifetime.
// Session shutdown releases connections and players, but keeps these bindings.

// 子结构体：PlayerInfoUpdate 相关引用（从 150 个字段里拆出来）
struct PlayerInfoUpdateRefs {
    jclass packetCls = nullptr;
    jmethodID bufCtor = nullptr;
    jmethodID writeMid = nullptr;
    jmethodID entriesMidA = nullptr;
    jmethodID entriesMidB = nullptr;
    jmethodID actionsMid = nullptr;
    jmethodID ctor = nullptr;
    jmethodID entryCtor = nullptr;
    jclass entryCls = nullptr;
    jmethodID entryProfileIdMid = nullptr;
    jmethodID entryGameModeMid = nullptr;
    jmethodID entryLatencyMid = nullptr;
    jmethodID entryDisplayNameMid = nullptr;
    jmethodID gameTypeGetIdMid = nullptr;
    jmethodID fbbWriteComponentMid = nullptr;
    jmethodID listSizeMid = nullptr;
    jmethodID listGetMid = nullptr;
    jmethodID byteBufGetByteMid = nullptr;
    jclass enumSetCls = nullptr;
    jmethodID enumSetNoneOfMid = nullptr;
    jclass actionCls = nullptr;
    jobject actionAddPlayer = nullptr;
    jobject actionUpdateGameMode = nullptr;
    jobject actionUpdateListed = nullptr;
    jobject actionUpdateLatency = nullptr;
    jobject actionUpdateDisplayName = nullptr;
    jclass collectionCls = nullptr;
    jmethodID collectionContainsMid = nullptr;
    jmethodID collectionAddMid = nullptr;
    jclass arrayListCls = nullptr;
    jmethodID arrayListCtor = nullptr;
    jmethodID arrayListAddMid = nullptr;
    jobject gameTypeSurvival = nullptr;

    // 检查所有引用是否都存在
    bool isReady() const {
        return packetCls && bufCtor && writeMid && entriesMidA && entriesMidB && actionsMid && ctor && entryCtor &&
            entryCls && entryProfileIdMid && entryGameModeMid && entryLatencyMid && entryDisplayNameMid &&
            gameTypeGetIdMid && fbbWriteComponentMid && listSizeMid && listGetMid && byteBufGetByteMid &&
            enumSetCls && enumSetNoneOfMid && actionCls && actionAddPlayer && actionUpdateGameMode &&
            actionUpdateListed && actionUpdateLatency && actionUpdateDisplayName && collectionCls &&
            collectionContainsMid && collectionAddMid && arrayListCls && arrayListCtor && arrayListAddMid &&
            gameTypeSurvival;
    }
};

// 子结构体：Channel 相关引用（从 150 个字段里拆出来）
struct ChannelRefs {
    jclass channelCls = nullptr;
    jmethodID pipelineMid = nullptr;
    jmethodID writeAndFlushMid = nullptr;
    jmethodID attrMid = nullptr;
    jmethodID configMid = nullptr;
    jmethodID closeMid = nullptr;
    jmethodID configSetOptionMid = nullptr;
    jmethodID configSetAutoReadMid = nullptr;
    jobject tcpNoDelayOption = nullptr;
    jobject booleanTrue = nullptr;
};

// 子结构体：Pipeline 相关引用
struct PipelineRefs {
    jclass pipelineCls = nullptr;
    jmethodID addLastMid = nullptr;
    jmethodID addBeforeMid = nullptr;    // (Ljava/lang/String;Lio/netty/channel/ChannelHandler;)Lio/netty/channel/ChannelPipeline;
    jmethodID removeNameMid = nullptr;
    jmethodID getHandlerMid = nullptr;
    jmethodID getClassMid = nullptr;
    jmethodID replaceMid = nullptr;
    jclass attributeCls = nullptr;
    jmethodID attributeSetMid = nullptr;
};

struct JavaBindings {
    jclass initClass = nullptr;
    jmethodID initCtor = nullptr;
    jclass handlerClass = nullptr;
    jmethodID handlerCtor = nullptr;
    jclass mainGateClass = nullptr;
    jmethodID mainGateCtor = nullptr;
    jclass connectionCls = nullptr;
    jmethodID connectionSendMid = nullptr;
    jfieldID connectionChannelFid = nullptr;
    jobject statusResponse = nullptr;
    jobject statusClassLoader = nullptr;
    jmethodID mcGetCurrentServerMid = nullptr;
    jfieldID serverDataNameFid = nullptr;
    jfieldID serverDataAddressFid = nullptr;
    jmethodID contextChannelMid = nullptr;
    jclass pongResponsePacketCls = nullptr;
    jmethodID pongResponsePacketCtor = nullptr;
    jclass statusRequestPacketCls = nullptr;
    jclass pingRequestPacketCls = nullptr;
    jfieldID pingRequestPacketTimeFid = nullptr;
    jfieldID intentionPacketIntentFid = nullptr;

    // Channel 相关引用（拆到子结构体）
    ChannelRefs channel;

    // Pipeline 相关引用（拆到子结构体）
    PipelineRefs pipeline;

    jclass gameProfileCls = nullptr;
    jmethodID gameProfileCtor = nullptr;
    jclass minecraftCls = nullptr;
    jmethodID mcGetInstanceMid = nullptr;
    jmethodID mcGetGameProfileMid = nullptr;
    jclass friendlyBufCls = nullptr;
    jmethodID friendlyBufCtor = nullptr;
    jmethodID fbbWriteByteMid = nullptr;
    jmethodID fbbWriteBooleanMid = nullptr;
    jmethodID fbbWriteVarIntMid = nullptr;
    jmethodID fbbWriteUUIDMid = nullptr;
    jmethodID fbbWriteUtfMid = nullptr;
    jmethodID fbbWriteGpPropsMid = nullptr;
    jclass unpooledCls = nullptr;
    jmethodID unpooledBufferMid = nullptr;

    // PlayerInfoUpdate 相关引用（拆到子结构体）
    PlayerInfoUpdateRefs piu;

    jclass customPayloadPacketCls = nullptr;
    jclass setPlayerTeamPacketCls = nullptr;
    jmethodID setPlayerTeamCtor = nullptr;
    jfieldID setPlayerTeamParametersFid = nullptr;
    jfieldID setPlayerTeamMethodFid = nullptr;
    jfieldID setPlayerTeamNameFid = nullptr;
    jfieldID setPlayerTeamPlayersFid = nullptr;
    jmethodID userGetGameProfileMid = nullptr;
    jmethodID gameProfileGetNameMid = nullptr;
    jmethodID gameProfileGetPropsMid = nullptr;
    jclass userCls = nullptr;
    jmethodID userGetProfileIdMid = nullptr;
    jmethodID mcGetUserMid = nullptr;
    jmethodID uuidGetMsbMid = nullptr;
    jmethodID uuidGetLsbMid = nullptr;
    jclass loginFinishedPacketCls = nullptr;
    jmethodID loginFinishedPacketCtor = nullptr;
    jclass helloPacketCls = nullptr;
    jfieldID helloPacketNameFid = nullptr;
    jclass intentPacketCls = nullptr;
    jclass uuidCls = nullptr;
    jmethodID uuidNameUuidFromBytesMid = nullptr;
    jclass bundlePacketCls = nullptr;
    jmethodID bundleSubPacketsMid = nullptr;
    jmethodID iterableIteratorMid = nullptr;
    jmethodID iteratorHasNextMid = nullptr;
    jmethodID iteratorNextMid = nullptr;
    jmethodID mcGetConnectionMid = nullptr;
    jmethodID cplGetConnectionMid = nullptr;
    jmethodID teleportAckId = nullptr;

    // ---- 1.21.8 protocol machinery ----
    jclass packetDecoderCls = nullptr;
    jmethodID packetDecoderCtor = nullptr;        // (ProtocolInfo)V
    jclass packetEncoderCls = nullptr;
    jmethodID packetEncoderCtor = nullptr;        // (ProtocolInfo)V
    jfieldID packetDecoderProtoFid = nullptr;     // PacketDecoder.protocolInfo
    jfieldID packetEncoderProtoFid = nullptr;     // PacketEncoder.protocolInfo
    jclass unconfiguredInboundCls = nullptr;      // UnconfiguredPipelineHandler$Inbound
    jclass unconfiguredOutboundCls = nullptr;     // UnconfiguredPipelineHandler$Outbound

    jmethodID byteBufWriteByteMid = nullptr;      // ByteBuf.writeByte(I)Lio/netty/buffer/ByteBuf;
    jmethodID byteBufWriteBytesMid = nullptr;     // ByteBuf.writeBytes(Lio/netty/buffer/ByteBuf;II)Lio/netty/buffer/ByteBuf;
    jmethodID byteBufWriterIndexMid = nullptr;    // ByteBuf.writerIndex()I
    jmethodID byteBufReleaseMid = nullptr;        // ByteBuf.release()Z

    jclass varintFrameDecoderCls = nullptr;
    jmethodID varintFrameDecoderCtor = nullptr;   // (BandwidthDebugMonitor)V
    jclass varintPrependerCls = nullptr;
    jmethodID varintPrependerCtor = nullptr;      // ()V
    jclass localSampleLoggerCls = nullptr;
    jmethodID localSampleLoggerCtor = nullptr;    // (I)V
    jclass bandwidthMonitorCls = nullptr;
    jmethodID bandwidthMonitorCtor = nullptr;     // (LocalSampleLogger)V
    jclass handshakeProtocolsCls = nullptr;
    jfieldID handshakeServerboundFid = nullptr;
    jclass loginProtocolsCls = nullptr;
    jfieldID loginServerboundFid = nullptr;
    jfieldID loginClientboundFid = nullptr;
    jclass statusProtocolsCls = nullptr;
    jfieldID statusServerboundFid = nullptr;
    jfieldID statusClientboundFid = nullptr;
    jclass configProtocolsCls = nullptr;
    jfieldID configServerboundFid = nullptr;
    jfieldID configClientboundFid = nullptr;
    jclass connectionProtocolCls = nullptr;
    jobject protoPlay = nullptr;                  // ConnectionProtocol.PLAY
    jmethodID protocolInfoIdMid = nullptr;        // ProtocolInfo.id()
    jobject playServerboundProto = nullptr;       // extracted from A's live connection
    jobject playClientboundProto = nullptr;
    jobject finishConfigInstance = nullptr;       // ClientboundFinishConfigurationPacket.INSTANCE
    jclass selectKnownPacksCls = nullptr;         // configuration.ClientboundSelectKnownPacks
    jmethodID selectKnownPacksCtor = nullptr;     // <init>(Ljava/util/List;)V
    jclass registryDataCls = nullptr;             // configuration.ClientboundRegistryDataPacket
    jmethodID registryDataCtor = nullptr;         // <init>(Lnet/minecraft/resources/ResourceKey;Ljava/util/List;)V
    jclass updateTagsPacketCls = nullptr;         // common.ClientboundUpdateTagsPacket
    jclass addEntityPacketCls = nullptr;          // game.ClientboundAddEntityPacket（A 端类）
    jmethodID addEntityIdMid = nullptr;           // getId()I，重放去重用
    jclass registriesCls = nullptr;               // net.minecraft.core.registries.Registries
    jfieldID wolfSoundVariantFid = nullptr;         // Registries.WOLF_SOUND_VARIANT (ResourceKey)
    jclass collectionsCls = nullptr;              // java.util.Collections
    jmethodID emptyListMid = nullptr;             // Collections.emptyList()Ljava/util/List;
    jclass clientIntentCls = nullptr;             // handshake.ClientIntent
    jobject clientIntentLogin = nullptr;
    jobject clientIntentStatus = nullptr;

    // ---- 1.21.8 snapshot helpers ----
    jobject vec3Zero = nullptr;                   // Vec3.ZERO
    jobject entityTypePlayer = nullptr;           // EntityType.PLAYER

    // ---- v1.1.1.2: policy rewrite 桥（NoopBridge）----
    jclass noopBridgeCls = nullptr;               // com.twinproxypatch.NoopBridge
    jmethodID noopBridgeMakeMid = nullptr;        // makeNoop(Object)Object
};

} // namespace proxy_server

// ---- [merged] state.h ----
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <vector>

namespace proxy_server {

#define kInitSuper (JniS(kJ_0266))
#define kHandlerSuper (JniS(kJ_0267))
#define kLanMotd (JniS(kJ_0268))
constexpr jint kProxyPort = 25565;

#define kInitChannelDesc (JniS(kJ_0269))
#define kChannelReadDesc (JniS(kJ_0216))
#define kChannelActiveDesc (JniS(kJ_0219))
#define kChannelInactiveDesc (JniS(kJ_0219))

enum class ClientState { AwaitHandshake, AwaitLogin, Configuring, Play, Syncing, AwaitReady };

struct PlayerIdentity {
    jobject uuid = nullptr;
    jstring name = nullptr;
    jobject profile = nullptr; // GameProfile, used for tab-list Entry construction
    unsigned char uuidBytes[16] = {};
    bool ready = false;
};

struct ServerState {
    JavaBindings refs;
    bool bindingsReady = false;

    // Controller thread owns listener startup and shutdown.
    bool bound = false;
    jobject listener = nullptr;
    jobject eventLoop = nullptr;
    jobject lanPinger = nullptr;
    std::atomic_bool stopping{true};
    std::atomic_bool midSession{false};

    // Lock order: dispatchMutex, then clientMutex or targetMutex.
    // Never hold these locks while waiting for Minecraft's main thread.
    std::recursive_mutex dispatchMutex;
    LoginHandoff handoff;
    std::vector<jobject> pendingPackets; // Owned global refs, released on drain/stop.
    PlayerIdentity aPlayer;
    PlayerIdentity bPlayer;
    TeamState teams;

    std::mutex clientMutex;
    jobject clientChannel = nullptr; // Owned global ref.
    std::atomic<ClientState> clientState{ClientState::AwaitHandshake};
    std::mutex targetMutex;
    jobject targetConnection = nullptr; // Owned global ref.

    std::mutex childrenMutex;
    std::vector<jweak> children; // Weak refs: status queries must not retain channels.

    // Main-thread gate for injection before A connects to a server.
    std::mutex gateMutex;
    std::condition_variable gateChanged;
    bool clientConnected = false;
    bool gateCancelled = false;
    unsigned gateTasks = 0;

    // 1.21.8: B's PLAY codecs are deferred until A's live connection reaches PLAY.
    // Guarded by dispatchMutex (BServer_ForwardToB and finishBLogin hold it).
    bool bPlayPending = false;
    bool bPlayReady = false;

    // 1.21.8: whether ClientboundFinishConfigurationPacket was already sent to B
    bool bFinishSent = false;

    // A's ClientboundUpdateTagsPacket, cached during CONFIGURATION and forwarded
    // to B right after the registry stream. B decodes registry entries that
    // reference tags (e.g. enchantments referencing #minecraft:enchantable/mace);
    // without the tags B fails with "Missing tag ... in 'minecraft:item'".
    jobject cachedTagsPacket = nullptr; // Owned global ref.
};

inline constexpr size_t kMaxPendingPackets = 8192;
extern ServerState server;

} // namespace proxy_server
