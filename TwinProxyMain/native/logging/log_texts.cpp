// log_texts.cpp - 全部日志文案预制表 + 统一输出器
#include "log_texts.h"
#include "proxy.h"
#include <cstdarg>
#include <cstdio>
#include <cstddef>
#include <string.h>

// env.cpp 提供：读 paths.ini 解析项目根（日志落 <项目根>\logs）
bool GetProjectRoot(char* out, size_t cap);

namespace logtext {

// 日志文案加密（v1.2.3.8）
#define TP_USE_ENCRYPTED_TEXTS 1

#if defined(TP_USE_ENCRYPTED_TEXTS)

struct EncBlob {
    const unsigned char* p;
    unsigned short len;
};

// 与 scripts/enc_log_texts.py 的 key_at 逐位对应，改一侧必须同步另一侧
static inline unsigned char KeyAt(unsigned idx, unsigned i) {
    unsigned k0 = 0x9E3779B1u * (idx + 1u);
    return static_cast<unsigned char>(((k0 >> ((i % 4) * 8)) & 0xFFu) ^ ((i * 37u) & 0xFFu));
}

static const char* DecodeBlob(const EncBlob& e, unsigned idx, char* buf, size_t cap) {
    if (!e.p || e.len + 1u > cap) return nullptr;
    for (unsigned i = 0; i < e.len; ++i)
        buf[i] = static_cast<char>(e.p[i] ^ KeyAt(idx, i));
    buf[e.len] = '\0';
    return buf;
}

#include "log_texts_enc.inc"

#else

static const char* const kTexts[LT_COUNT] = {
    /* LT_CLASSFILELOADHOOK_01 */ "ClassFileLoadHook fired for %s (len=%d)",
    /* LT_MSG_01        */ "  ...but g_hook not valid yet, skipping",
    /* LT_CHANNELACTIVE_01 */ "  channelActive(%s) NOT FOUND in %s",
    /* LT_PATCHED_01    */ "  patched channelActive OK, mref=%u",
    /* LT_JVMTI_01      */ "  jvmti->Allocate failed",
    /* LT_EMITTED_01    */ "  emitted patched bytes: %u -> %u",
    /* LT_EXCEPTION_01  */ "  exception in patcher: %s",
    /* LT_UNKNOWN_01    */ "  unknown exception in patcher",
    /* LT_DUMP_01       */ "  [ck] AddCapabilities...",
    /* LT_DUMP_02       */ "  [ck] AddCapabilities OK",
    /* LT_DUMP_03       */ "  [ck] SetEventCallbacks OK",
    /* LT_DUMP_04       */ "  [ck] ClassFileLoadHook ENABLED",
    /* LT_DUMP_05       */ "  [ck] GetLoadedClasses...",
    /* LT_DUMP_06       */ "  [ck] GetLoadedClasses OK (%d classes)",
    /* LT_DUMP_07       */ "  [ck] RetransformClasses(Connection)...",
    /* LT_DUMP_08       */ "  [ck] RetransformClasses OK",
    /* LT_CONNECTION_01 */ "Connection hook: RetransformClasses failed err=%d",
    /* LT_RETRANSFORMIFLOADED_01 */ "RetransformIfLoaded: enumerated %d classes, found %d Connection, retransformed %d",
    /* LT_STOP_01       */ "STOP: Connection hook disabled and retransformed",
    /* LT_DUMP_09       */ "[DBG] %s",
    /* LT_DUMP_10       */ "[%s] %s",
    /* LT_GETMINECRAFTCLASSLOADER_01 */ "GetMinecraftClassLoader: enumerating %d threads",
    /* LT_THREAD_01     */ "  thread[%d] name='%s' has_loader=%d",
    /* LT_MSG_02        */ "     -> can load MC.Connection, PICKED",
    /* LT_INTEGRITY_01  */ "INTEGRITY: .text baseline captured (%lu bytes, crc=0x%08lX, cost=%llu ms)",
    /* LT_INTEGRITY_02  */ "INTEGRITY: baseline NOT captured - .text section not found",
    /* LT_FINDMETHODBYDESCRIPTOR_01 */ "  findMethodByDescriptor(%s, static=%d): '%s'",
    /* LT_FINDMETHODSBYDESCRIPTOR_01 */ "  findMethodsByDescriptor(%s)[%d]: '%s'",
    /* LT_FINDMETHODBYDESCRIPTOREXCEPT_01 */ "  findMethodByDescriptorExcept(%s): '%s'",
    /* LT_FINDFIELDBYDESCRIPTOR_01 */ "  findFieldByDescriptor(%s, static=%d): '%s'",
    /* LT_BSERVER_01    */ "BServer: cannot find class %s",
    /* LT_START_01      */ "START: enabling proxy",
    /* LT_BUILD_01      */ "BUILD: native-snapshot %s %s pid=%lu",
    /* LT_START_02      */ "START: BLOCKED - debugger detected",
    /* LT_START_03      */ "START: BLOCKED - memory integrity check failed",
    /* LT_START_04      */ "START: cancelled (user)",
    /* LT_START_05      */ "START: InstallHookBridge -> %d",
    /* LT_START_06      */ "START: BLOCKED - debugger detected (mid)",
    /* LT_START_07      */ "START: BLOCKED - memory integrity check failed (mid)",
    /* LT_START_08      */ "START: relay handler failed",
    /* LT_START_09      */ "START: relay handler installed; starting runtime gate",
    /* LT_START_10      */ "START: gate started; installing connection hook",
    /* LT_START_11      */ "START: connection hook failed",
    /* LT_START_12      */ "START: connection hook ok; installing B server",
    /* LT_START_13      */ "START: B server install failed",
    /* LT_START_14      */ "START: B server installed; waiting for A's live connection",
    /* LT_START_15      */ "START: live connection state=%d",
    /* LT_START_16      */ "START: failed to resolve A's connection; proxy will suspend",
    /* LT_START_17      */ "START: active on port 25565",
    /* LT_STOP_02       */ "STOP: draining native callbacks",
    /* LT_STOP_03       */ "STOP: callbacks still running; cleanup will retry",
    /* LT_STOP_04       */ "STOP: proxy suspended; re-inject from TwinProxy to resume",
    /* LT_RUNTIME_01    */ "Runtime: resident controller started",
    /* LT_RUNTIME_02    */ "Runtime: uninstall event created (PID %lu)",
    /* LT_RUNTIME_03    */ "Runtime: could not attach to JVM",
    /* LT_RUNTIME_04    */ "Runtime: JVMTI unavailable",
    /* LT_RUNTIME_05    */ "Runtime: local frame allocation failed",
    /* LT_RUNTIME_06    */ "Runtime loop exception: %s",
    /* LT_RUNTIME_07    */ "Runtime loop unknown exception",
    /* LT_RUNTIME_08    */ "Runtime: uninstall requested, shutting down...",
    /* LT_RUNTIME_09    */ "Runtime: DLL unloading complete",
    /* LT_RELAY_01      */ "Relay channelRead exception: %s",
    /* LT_RELAY_02      */ "Relay channelRead unknown exception",
    /* LT_RELAY_03      */ "Relay write exception: %s",
    /* LT_RELAY_04      */ "Relay write unknown exception",
    /* LT_ATTACH_01     */ "Attach: NewObject(RelayHandler) FAILED",
    /* LT_ATTACH_02     */ "Attach: addBefore(packet_handler,...) THREW, falling back to addFirst",
    /* LT_ATTACH_03     */ "Attach: addFirst ALSO threw - giving up",
    /* LT_ATTACH_04     */ "Attach: %s as %s (class %s)",
    /* LT_ATTACH_05     */ "Attach: entering ctx=%p",
    /* LT_ATTACH_06     */ "Attach: g_relay invalid, installing",
    /* LT_ATTACH_07     */ "Attach: install failed",
    /* LT_ATTACH_08     */ "Attach: ctx.pipeline() FAILED",
    /* LT_ATTACH_09     */ "Attach: got pipeline=%p",
    /* LT_ATTACHOBJ_01  */ "AttachObj: install failed",
    /* LT_STOP_05       */ "STOP: relay detach pending=%zu",
    /* LT_STATUS_01     */ "STATUS: response unavailable; gameplay listener will still start",
    /* LT_PIU_01        */ "  piu: %d ()List accessor(s) cached",
    /* LT_BSERVER_02    */ "BServer: ClientboundBundlePacket not found - bundles won't be expanded",
    /* LT_CACHEJAVAREFS_01 */ "cacheJavaRefs: send=%p chFid=%p dec=%p enc=%p protoPlay=%p loginSB=%p loginCB=%p statusSB=%p statusCB=%p cfgSB=%p cfgCB=%p lfpCtor=%p helloName=%p intentFid=%p finishCfg=%p",
    /* LT_MIRROR_01     */ "mirror: single-entry PlayerInfoUpdate to B (gameMode=%d listed=%d latency=%d display=%d)",
    /* LT_BUNDLE_01     */ "bundle: depth limit %d hit, aborting expansion",
    /* LT_BUNDLE_02     */ "bundle: forwarded=%d, null-subs=%d (skipped)",
    /* LT_BSERVER_03    */ "BServer: RX %s (state=%d)",
    /* LT_BSERVER_04    */ "BServer: intention -> STATUS",
    /* LT_BSERVER_05    */ "BServer: intention -> LOGIN",
    /* LT_STATUS_02     */ "STATUS: closing query because response initialization failed",
    /* LT_STATUS_03     */ "STATUS: replied MOTD '%s'",
    /* LT_BSERVER_06    */ "BServer: replied Pong(%lld)",
    /* LT_LOGIN_01      */ "login-ack: missing configuration bindings; closing B",
    /* LT_LOGIN_02      */ "login-ack: missing select-known-packs bindings; skipping",
    /* LT_BSERVER_07    */ "BServer: B acknowledged login; configuration phase started",
    /* LT_BSERVER_08    */ "BServer: B selected known packs; registry=%d ending CONFIGURATION",
    /* LT_MID_LOGIN_01  */ "mid-login: B acknowledged world snapshot; control handed to B",
    /* LT_PLAY_01       */ "PLAY: drop B->A %s (policy, total=%u)",
    /* LT_DUMP_11       */ "DUMP[%s] %d declared fields:",
    /* LT_DUMP_12       */ "DUMP[%s]   %s %s = %s",
    /* LT_FORWARD_01    */ "forward: skipped packet (%s)",
    /* LT_FORWARD_02    */ "forward: skipped packet (non-std exception)",
    /* LT_A_01          */ "A->tags: cached ClientboundUpdateTagsPacket",
    /* LT_POLICY_01     */ "POLICY: dropped %lld packets (TwinProxy.json rule, type=%s)",
    /* LT_POLICY_02     */ "POLICY: rewrite rule needs B-side NoopBridge (absent on A); degrading to drop (type=%s)",
    /* LT_POLICY_03     */ "POLICY: rewrite failed, dropping type=%s",
    /* LT_POLICY_04     */ "POLICY: rewrote %lld packets to noop (rule, type=%s)",
    /* LT_FWD_01        */ "FWD: %lld packets forwarded (sampled)",
    /* LT_MID_LOGIN_02  */ "mid-login: live packet buffer exhausted; snapshot cancelled",
    /* LT_BSERVER_09    */ "BServer: deferred PLAY codecs adopted at A's first PLAY packet",
    /* LT_SLOW_01       */ "SLOW forward: %.1fms %s",
    /* LT_CLAIM_01      */ "claim: %s -> %s",
    /* LT_INPUTLOCK_01  */ "inputlock: A window set WS_EX_NOACTIVATE + KILLFOCUS (input disabled, B controls the player)",
    /* LT_INPUTLOCK_02  */ "inputlock: A window restored (input re-enabled)",
    /* LT_DUMP_13       */ "[A-CLOSE] no target A connection cached; nothing to close",
    /* LT_DUMP_14       */ "[A-CLOSE] Connection.channel is null (not yet channelActive?)",
    /* LT_DUMP_15       */ "[A-CLOSE] A's netty channel to remote server closed directly",
    /* LT_DLL_01        */ "TwinProxy DLL v1.3.6.9 loaded (build %s %s)",
    /* LT_BSERVER_10    */ "BServer: defining Java bindings (init/handler/refs)",
    /* LT_BSERVER_11    */ "BServer: bindings ready=%d",
    /* LT_BSERVER_12    */ "BServer: calling bindServer",
    /* LT_BSERVER_13    */ "BServer: bindServer ok=%d",
    /* LT_BSERVER_14    */ "BServer: bound; starting LAN announcement",
    /* LT_BSERVER_15    */ "BServer: applying A input lock",
    /* LT_BSERVER_16    */ "BServer: install complete",
    /* LT_MID_LOGIN_03  */ "mid-login: snapshot failed or timed out; B closed and A retains control",
    /* LT_STOP_06       */ "STOP: cleanup incomplete; reactivation blocked until remaining tasks finish",
    /* LT_STOP_07       */ "STOP: B disconnected; listener, LAN announcement and event loops stopped; A retained",
    /* LT_DUMP_16       */ "[MAIN-GATE] Minecraft ClassLoader unavailable",
    /* LT_DUMP_17       */ "[MAIN-GATE] Minecraft class unavailable",
    /* LT_DUMP_18       */ "[MAIN-GATE] Minecraft getInstance/execute lookup failed",
    /* LT_DUMP_19       */ "[MAIN-GATE] failed to create Minecraft gate task",
    /* LT_DUMP_20       */ "[MAIN-GATE] task %s on A Render thread",
    /* LT_BSERVER_17    */ "BServer: target A connection = %p",
    /* LT_MID_SESSION_01 */ "mid-session: connection.channel null",
    /* LT_MID_SESSION_02 */ "mid-session: channel.pipeline() null",
    /* LT_MID_SESSION_03 */ "mid-session: captured A's live Connection + attached relay (A already in-game)",
    /* LT_SNAPSHOT_01   */ "snapshot: boundary lock acquired",
    /* LT_SNAPSHOT_02   */ "snapshot: boundary lock BUSY after 2s - degraded snapshot without pending clear",
    /* LT_MIRROR_02     */ "mirror: cached A's real UUID for tab-list mirroring",
    /* LT_TEAM_01       */ "team-mirror: cached A's name = '%s'",
    /* LT_SELF_01       */ "self-info: skipped (netease PlayerInfoUpdate codec incompatible)",
    /* LT_MID_LOGIN_04  */ "mid-login: B write watermark raised to 512MB/1GB",
    /* LT_DUMP_21       */ "  [%s] field %s = %s (%s%s)",
    /* LT_DUMP_22       */ "    [%s] key[%d] = %s",
    /* LT_DUMP_23       */ "  [%s] %s: MAP",
    /* LT_DUMP_24       */ "    [%s] %s -> %s",
    /* LT_DUMP_25       */ "  [%s] %s: COLL",
    /* LT_DUMP_26       */ "    [%s] elem[%d] = %s",
    /* LT_DUMP_27       */ "  [%s] %s: %s (drilling)",
    /* LT_DUMP_28       */ "  [%s] %s: %s",
    /* LT_DUMP_29       */ "  [%s] %s: null",
    /* LT_MID_LOGIN_05  */ "mid-login: target/mc unavailable (mc=%p target=%p)",
    /* LT_MID_LOGIN_06  */ "mid-login: capture failed (captured=false)",
    /* LT_MID_LOGIN_07  */ "mid-login: pending JNI exception after successful capture",
    /* LT_MID_LOGIN_08  */ "mid-login: dispatch mutex wait was %lldms",
    /* LT_MID_LOGIN_09  */ "mid-login: write watchdog expired at packet %zu/%zu (elapsed=%lldms); aborting burst",
    /* LT_MID_LOGIN_10  */ "mid-login: write failed at packet %zu/%zu (elapsed=%lldms)",
    /* LT_MID_LOGIN_11  */ "mid-login: written %zu/%zu packets (elapsed=%lldms)",
    /* LT_MID_LOGIN_12  */ "mid-login: write phase aborted (stopping=%d handoff=%d)",
    /* LT_MID_LOGIN_13  */ "mid-login: snapshot queued packets=%d elapsed=%lldms",
    /* LT_LOGIN_03      */ "login: no hello.name field",
    /* LT_LOGIN_04      */ "login: hello.name is null",
    /* LT_LOGIN_05      */ "login: B says name='%s'",
    /* LT_LOGIN_06      */ "login: computed offline UUID",
    /* LT_LOGIN_07      */ "login: no GameProfile ctor",
    /* LT_LOGIN_08      */ "login: no LoginFinished ctor",
    /* LT_LOGIN_09      */ "login: sent ClientboundLoginFinishedPacket to B",
    /* LT_LOGIN_10      */ "login: waiting for B's LoginAcknowledged -> CONFIGURATION",
    /* LT_LOGIN_11      */ "login: B finished configuration but A not in PLAY yet; PLAY codecs deferred",
    /* LT_LOGIN_12      */ "login: protocol switched to PLAY (codecs from A)",
    /* LT_LOGIN_13      */ "login: mid-session - rebuilding login for B from A's state",
    /* LT_MID_LOGIN_14  */ "mid-login: reconstruction failed; closing B instead of entering empty PLAY",
    /* LT_MID_LOGIN_15  */ "mid-login: snapshot flush %zu packets: %s",
    /* LT_MID_LOGIN_16  */ "mid-login: snapshot sent; waiting for B initialization acknowledgement",
    /* LT_LOGIN_14      */ "login: B in PLAY (empty world); released A's Render thread - A now connects and its live join stream feeds B",
    /* LT_REGISTRY_01   */ "registry: %s %s",
    /* LT_REGISTRY_02   */ "registry: filter ns=%s -> %s",
    /* LT_REGISTRY_03   */ "registry: collector callback exception",
    /* LT_REGISTRY_04   */ "registry: scanned %d registries for tags (kept=%d)",
    /* LT_REGISTRY_05   */ "registry: sent A's tags to B (from %d registries)",
    /* LT_REGISTRY_06   */ "registry: mc loader unavailable",
    /* LT_REGISTRY_07   */ "registry: collector class unavailable",
    /* LT_REGISTRY_08   */ "registry: forwarded A's cached tags to B",
    /* LT_REGISTRY_09   */ "registry: streamed %d registry packets to B",
    /* LT_TEAMS_01      */ "teams: %s",
    /* LT_BSERVER_18    */ "BServer: extracting A's connection codecs for transparent forwarding",
    /* LT_BSERVER_19    */ "BServer: extracted A's PLAY ProtocolInfo (serverbound=%p clientbound=%p)",
    /* LT_BSERVER_20    */ "BServer: initChannel for incoming ch=%p",
    /* LT_BSERVER_21    */ "BServer: TCP_NODELAY set on B channel",
    /* LT_PIPELINE_01   */ "  pipeline() failed",
    /* LT_SPLITTER_01   */ "  splitter unavailable; closing channel",
    /* LT_INCOMING_01   */ "  Incoming channel ready; waiting for STATUS or LOGIN intention",
    /* LT_INITCHANNEL_01 */ "initChannel exception: %s",
    /* LT_INITCHANNEL_02 */ "initChannel unknown exception",
    /* LT_BSERVER_22    */ "BServer: B channelActive",
    /* LT_BSERVER_23    */ "BServer: B channelInactive",
    /* LT_BSERVER_24    */ "BServer: B gone; mid-session - leaving A's connection intact, A resumes control",
    /* LT_CHANNELINACTIVE_01 */ "channelInactive exception: %s",
    /* LT_CHANNELINACTIVE_02 */ "channelInactive unknown exception",
    /* LT_DUMP_30       */ "[MAIN-GATE] released (connected=%d cancelled=%d)",
    /* LT_DUMP_31       */ "[MAIN-GATE] exception in gate run",
    /* LT_CHANNELREAD_01 */ "channelRead exception: %s",
    /* LT_CHANNELREAD_02 */ "channelRead unknown exception",
    /* LT_BSERVER_25    */ "BServer: defined ServerChannelInit as %s",
    /* LT_BSERVER_26    */ "BServer: defined BSideHandler as %s",
    /* LT_BSERVER_27    */ "BServer: defined A main-thread gate as %s",
    /* LT_LAN_01        */ "LAN: announcing MOTD '%s', port %d",
    /* LT_LAN_02        */ "LAN: announcement unavailable; direct connections remain available",
    /* LT_BSERVER_28    */ "BServer/bind: loading netty classes",
    /* LT_BSERVER_29    */ "BServer/bind: netty classes missing (%d %d %d %d)",
    /* LT_BSERVER_30    */ "BServer/bind: creating event loop + bootstrap",
    /* LT_BSERVER_31    */ "BServer: bound 0.0.0.0:25565 (all interfaces, LAN-wide)",
    /* LT_STATUS_04     */ "STATUS: cannot allocate local frame",
    /* LT_STATUS_05     */ "STATUS: %s response ready, TwinProxy MOTD",
    /* LT_STATUS_06     */ "STATUS: response build failed at %s",
    /* LT_NATIVE_01     */ "Native_onChannelActive fired: conn=%p ctx=%p",
    /* LT_NATIVE_02     */ "Native_onChannelActive returning",
    /* LT_ONCHANNELACTIVE_01 */ "onChannelActive exception: %s",
    /* LT_ONCHANNELACTIVE_02 */ "onChannelActive unknown exception",
    /* LT_SNAPSHOT_03   */ "snapshot: captureNow begin",
    /* LT_SNAPSHOT_04   */ "snapshot: heap total=%lldMB free=%lldMB",
    /* LT_SNAPSHOT_05   */ "snapshot: heap diagnostic failed: %s",
    /* LT_SNAPSHOT_06   */ "snapshot: heap diagnostic failed (non-std C++ exception)",
    /* LT_SNAPSHOT_07   */ "snapshot: [1] reading connection/level/player",
    /* LT_SNAPSHOT_08   */ "snapshot: [2] connection match, reading level/player/gamemode",
    /* LT_SNAPSHOT_09   */ "snapshot: [3] reading registry + player pos",
    /* LT_SNAPSHOT_10   */ "snapshot: [4] reading chunk storage",
    /* LT_SNAPSHOT_11   */ "snapshot: [5] login+time packets built (view=%d cx=%d cz=%d)",
    /* LT_SNAPSHOT_12   */ "snapshot: [5b] building PlayerInfo Action enumset",
    /* LT_SNAPSHOT_13   */ "snapshot: iteration watchdog hit (>%llu ms) - truncated at %d, keeping A responsive",
    /* LT_SNAPSHOT_14   */ "snapshot: iteration truncated at %d (collection too large, keeping A responsive)",
    /* LT_SNAPSHOT_15   */ "snapshot: skipped item (%s)",
    /* LT_SNAPSHOT_16   */ "snapshot: skipped item (non-std)",
    /* LT_SNAPSHOT_17   */ "snapshot: iteration progress=%d",
    /* LT_SNAPSHOT_18   */ "snapshot: [5c] PlayerInfo entries collection start",
    /* LT_SNAPSHOT_19   */ "snapshot: [5c-1] online players=%d listed=%d",
    /* LT_SNAPSHOT_20   */ "snapshot: [5c] player #%d/%d getProfile FAILED",
    /* LT_SNAPSHOT_21   */ "snapshot: [5c] player #%d/%d getId FAILED",
    /* LT_SNAPSHOT_22   */ "snapshot: [5c] player #%d/%d getGameMode FAILED",
    /* LT_SNAPSHOT_23   */ "snapshot: [5c] player #%d/%d entry ctor FAILED",
    /* LT_SNAPSHOT_24   */ "snapshot: [5c] playerinfo entries ok=%d/%d",
    /* LT_SNAPSHOT_25   */ "snapshot: [5d] PlayerInfoUpdate SKIPPED (NetEase ctor hangs; B gets players from live stream)",
    /* LT_SNAPSHOT_26   */ "snapshot: [6] playerInfo skipped",
    /* LT_SNAPSHOT_27   */ "snapshot: [7] teams done, scanning %d chunks",
    /* LT_SNAPSHOT_28   */ "snapshot: [7b] chunks scanned=%d",
    /* LT_SNAPSHOT_29   */ "snapshot: skipped chunk %d (%s)",
    /* LT_SNAPSHOT_30   */ "snapshot: skipped chunk %d (non-std)",
    /* LT_SNAPSHOT_31   */ "snapshot: player chunk not loaded; retry %d",
    /* LT_SNAPSHOT_32   */ "snapshot: warning: player chunk still not loaded after retries",
    /* LT_SNAPSHOT_33   */ "snapshot: [8] chunks=%d",
    /* LT_SNAPSHOT_34   */ "snapshot: [8b] entity snapshot SKIPPED (NetEase entitiesForRendering hangs)",
    /* LT_SNAPSHOT_35   */ "snapshot: [9] entities skipped",
    /* LT_SNAPSHOT_36   */ "snapshot: [10] player state packets SKIPPED (NetEase ctor hang risk)",
    /* LT_MID_LOGIN_17  */ "mid-login: native snapshot chunks=%d packets=%zu position=%.2f,%.2f,%.2f",
    /* LT_SNAPSHOT_37   */ "snapshot: thread started (cancelled=%d)",
    /* LT_SNAPSHOT_38   */ "snapshot: boundary acquired; capturing A state",
    /* LT_SNAPSHOT_39   */ "snapshot: skipped (callback=%d cancelled=%d)",
    /* LT_MID_LOGIN_18  */ "mid-login: native snapshot failed: %s",
    /* LT_MID_LOGIN_19  */ "mid-login: native snapshot failed (non-std C++ exception)",
    /* LT_LOGIN_15      */ "login/raw: spawnInfo unavailable; falling back to encoder path",
    /* LT_LOGIN_16      */ "LOGIN-HEX: %s",
    /* LT_LOGIN_17      */ "LOGIN-HEX: total %d bytes",
    /* LT_LOGIN_18      */ "login/raw: all ByteBuf alloc paths failed; aborting raw login",
    /* LT_LOGIN_19      */ "login/raw: wrote %d raw bytes (dimTypeId via registry)",
    /* LT_SNAPSHOT_40   */ "snapshot write FAILED cause: %s",
    /* LT_SNAPSHOT_41   */ "snapshot write failed: %s",
    /* LT_SNAPSHOT_42   */ "snapshot write failed (non-std C++ exception)",
    /* LT_LOGIN_20      */ "position/raw: wrote %d raw bytes (teleportId=%d pos=%.2f,%.2f,%.2f)",
    /* LT_LOGIN_21      */ "gameevent/raw: wrote %d raw bytes (game_state_change reason=13 level_chunks_load_start)",
    /* LT_BLOCKDUMP_01  */ "blockdump: exported %d entries (total=%d) -> %s",
    /* LT_BLOCKDUMP_02  */ "blockdump: FAILED at stage %s",
    /* LT_BLOCKDUMP_03  */ "blockdump: start (scanning BLOCK_STATE_REGISTRY)",
    /* LT_LOGIN_22      */ "login: dimensionType holder id=%d (%s)",
    /* LT_STOP_08       */ "STOP: cleanup still failing after 5 tries; giving up this round (staying inactive)",
    /* LT_ANTIDEBUG_01  */ "ANTIDEBUG: soft signals mask=0x%X ignored (hard detected=%d)",
    /* LT_ANTIDEBUG_02  */ "ANTIDEBUG: current thread hidden from debugger (st=0x%lX)",
    /* LT_INTEGRITY_03  */ "INTEGRITY: embedded baseline check %s (mem=0x%08lX expect=0x%08lX)",
    /* LT_INTEGRITY_04  */ "INTEGRITY: no embedded baseline in image - dev build, startup check skipped",
    /* LT_INTEGRITY_05  */ "INTEGRITY: PE header erase %s (base=%p size=%lu)",
/* LT_MID_LOGIN_20  */ "mid-login: live packet dropped (%s) n=%u",
/* LT_MID_LOGIN_21  */ "mid-login: flush truncated after 3000ms, flushed=%d/%d",
/* LT_MID_LOGIN_22  */ "mid-login: raw resend round %d (handoff=%d)",
/* LT_MID_LOGIN_23  */ "position/raw future state=%d (-2=no mid -1=null 0=fail 1=ok 2=pending) tid=%d",
/* LT_MID_LOGIN_24  */ "mid-login: handoff channel ch=%p global=%p",
/* LT_MID_LOGIN_25  */ "b-server: stale clientChannel %p replaced by %p",
/* LT_SNAPSHOT_43   */ "snapshot: [5e] PlayerInfoUpdate sent via AllocObject (%d entries)",
/* LT_SNAPSHOT_44   */ "snapshot: [5e] PlayerInfoUpdate bypass failed: %s",
/* LT_UPLINK_01     */ "modui uplink: captured %d bytes from B",
/* LT_UPLINK_02     */ "Uplink: handler attached to B pipeline",
/* LT_UPLINK_03     */ "Uplink: attach to B pipeline FAILED"
/* LT_UPLINK_04     */ "modui uplink: forwarded %d bytes to S as-is",
/* LT_UPLINK_05     */ "modui uplink: raw forward failed, resent via agent (%d bytes)",
/* LT_ENTCACHE_01   */ "entity replay: cached add_entity id=%d (total=%d)",
/* LT_ENTCACHE_02   */ "entity replay: replayed %d entities to B (skipped lane=%d)",
/* LT_ENTCACHE_03   */ "entity replay: class unavailable (%s)",
/* LT_ENTCACHE_04   */ "entity replay: B already had %d of them, skipped",
};

// 中文文案表（v1.1.6.9）：与 kTexts 一一对应,索引相同、格式说明符顺序一致。
// 作用：日志按双语输出（英文原文一行 + 中文译文一行），不再依赖显示层机翻。
static const char* const kTextsZh[LT_COUNT] = {
    /* LT_CLASSFILELOADHOOK_01 */ "ClassFileLoadHook 已触发：%s（长度=%d）",
    /* LT_MSG_01        */ "  ...但 g_hook 尚无效，跳过",
    /* LT_CHANNELACTIVE_01 */ "  channelActive(%s) 在 %s 中未找到",
    /* LT_PATCHED_01    */ "  channelActive 已修补成功，mref=%u",
    /* LT_JVMTI_01      */ "  jvmti->Allocate 分配失败",
    /* LT_EMITTED_01    */ "  已发出修补后的字节：%u -> %u",
    /* LT_EXCEPTION_01  */ "  修补器异常：%s",
    /* LT_UNKNOWN_01    */ "  修补器未知异常",
    /* LT_DUMP_01       */ "  [ck] 申请能力 AddCapabilities...",
    /* LT_DUMP_02       */ "  [ck] 申请能力成功",
    /* LT_DUMP_03       */ "  [ck] 事件回调设置成功",
    /* LT_DUMP_04       */ "  [ck] ClassFileLoadHook 已启用",
    /* LT_DUMP_05       */ "  [ck] 取已加载类 GetLoadedClasses...",
    /* LT_DUMP_06       */ "  [ck] 取已加载类成功（%d 个类）",
    /* LT_DUMP_07       */ "  [ck] 重转换 Connection 类 RetransformClasses...",
    /* LT_DUMP_08       */ "  [ck] 重转换成功",
    /* LT_CONNECTION_01 */ "连接钩子：RetransformClasses 重转换失败，err=%d",
    /* LT_RETRANSFORMIFLOADED_01 */ "RetransformIfLoaded：枚举 %d 个类，找到 %d 个 Connection，重转换 %d 个",
    /* LT_STOP_01       */ "STOP：连接钩子已停用并完成重转换",
    /* LT_DUMP_09       */ "[DBG] %s",
    /* LT_DUMP_10       */ "[%s] %s",
    /* LT_GETMINECRAFTCLASSLOADER_01 */ "GetMinecraftClassLoader：正在枚举 %d 个线程",
    /* LT_THREAD_01     */ "  线程[%d] 名称='%s' 有类加载器=%d",
    /* LT_MSG_02        */ "     -> 能加载 MC.Connection，已选中",
    /* LT_INTEGRITY_01  */ "完整性：.text 基线已采集（%lu 字节，crc=0x%08lX，耗时=%llu 毫秒）",
    /* LT_INTEGRITY_02  */ "完整性：未采集到基线,.text 段未找到",
    /* LT_FINDMETHODBYDESCRIPTOR_01 */ "  findMethodByDescriptor(%s，静态=%d)：'%s'",
    /* LT_FINDMETHODSBYDESCRIPTOR_01 */ "  findMethodsByDescriptor(%s)[%d]：'%s'",
    /* LT_FINDMETHODBYDESCRIPTOREXCEPT_01 */ "  findMethodByDescriptorExcept(%s)：'%s'",
    /* LT_FINDFIELDBYDESCRIPTOR_01 */ "  findFieldByDescriptor(%s，静态=%d)：'%s'",
    /* LT_BSERVER_01    */ "假服务器：找不到类 %s",
    /* LT_START_01      */ "启动：正在启用代理",
    /* LT_BUILD_01      */ "构建：native-snapshot %s %s pid=%lu",
    /* LT_START_02      */ "启动：已阻止,检测到调试器",
    /* LT_START_03      */ "启动：已阻止,内存完整性校验失败",
    /* LT_START_04      */ "启动：已取消（用户操作）",
    /* LT_START_05      */ "启动：InstallHookBridge 结果 -> %d",
    /* LT_START_06      */ "启动：已阻止,检测到调试器（中途复查）",
    /* LT_START_07      */ "启动：已阻止,内存完整性校验失败（中途复查）",
    /* LT_START_08      */ "启动：中继处理器安装失败",
    /* LT_START_09      */ "启动：中继处理器已安装；正在启动运行期门控",
    /* LT_START_10      */ "启动：门控已启动；正在安装连接钩子",
    /* LT_START_11      */ "启动：连接钩子安装失败",
    /* LT_START_12      */ "启动：连接钩子就绪；正在安装假服务器",
    /* LT_START_13      */ "启动：假服务器安装失败",
    /* LT_START_14      */ "启动：假服务器已安装；等待 A 的实时连接",
    /* LT_START_15      */ "启动：实时连接状态=%d",
    /* LT_START_16      */ "启动：未能解析 A 的连接；代理将挂起",
    /* LT_START_17      */ "启动：已在本机 25565 端口活动",
    /* LT_STOP_02       */ "STOP：正在排空 native 回调",
    /* LT_STOP_03       */ "STOP：回调仍在运行；清理将重试",
    /* LT_STOP_04       */ "STOP：代理已挂起；从 TwinProxy 重新注入即可恢复",
    /* LT_RUNTIME_01    */ "运行期：常驻控制器已启动",
    /* LT_RUNTIME_02    */ "运行期：卸载事件已创建（PID %lu）",
    /* LT_RUNTIME_03    */ "运行期：无法附加到 JVM",
    /* LT_RUNTIME_04    */ "运行期：JVMTI 不可用",
    /* LT_RUNTIME_05    */ "运行期：本地帧分配失败",
    /* LT_RUNTIME_06    */ "运行期循环异常：%s",
    /* LT_RUNTIME_07    */ "运行期循环未知异常",
    /* LT_RUNTIME_08    */ "运行期：收到卸载请求，正在关闭...",
    /* LT_RUNTIME_09    */ "运行期：DLL 卸载完成",
    /* LT_RELAY_01      */ "中继 channelRead 异常：%s",
    /* LT_RELAY_02      */ "中继 channelRead 未知异常",
    /* LT_RELAY_03      */ "中继写入异常：%s",
    /* LT_RELAY_04      */ "中继写入未知异常",
    /* LT_ATTACH_01     */ "挂载：创建 RelayHandler 对象失败",
    /* LT_ATTACH_02     */ "挂载：addBefore(packet_handler,...) 抛出异常，回退到 addFirst",
    /* LT_ATTACH_03     */ "挂载：addFirst 同样抛出异常,放弃",
    /* LT_ATTACH_04     */ "挂载：%s 安装为 %s（类 %s）",
    /* LT_ATTACH_05     */ "挂载：进入上下文 ctx=%p",
    /* LT_ATTACH_06     */ "挂载：g_relay 无效，正在安装",
    /* LT_ATTACH_07     */ "挂载：安装失败",
    /* LT_ATTACH_08     */ "挂载：ctx.pipeline() 失败",
    /* LT_ATTACH_09     */ "挂载：已取得 pipeline=%p",
    /* LT_ATTACHOBJ_01  */ "挂载对象：安装失败",
    /* LT_STOP_05       */ "STOP：中继待分离任务=%zu",
    /* LT_STATUS_01     */ "状态查询：响应不可用；游戏监听仍会启动",
    /* LT_PIU_01        */ "  piu：已缓存 %d 个 ()List 访问器",
    /* LT_BSERVER_02    */ "假服务器：未找到 ClientboundBundlePacket,包束将不会展开",
    /* LT_CACHEJAVAREFS_01 */ "缓存 Java 引用：send=%p chFid=%p dec=%p enc=%p protoPlay=%p loginSB=%p loginCB=%p statusSB=%p statusCB=%p cfgSB=%p cfgCB=%p lfpCtor=%p helloName=%p intentFid=%p finishCfg=%p",
    /* LT_MIRROR_01     */ "镜像：向 B 发送单条玩家信息更新（游戏模式=%d 列表=%d 延迟=%d 显示=%d）",
    /* LT_BUNDLE_01     */ "包束：达到深度上限 %d，中止展开",
    /* LT_BUNDLE_02     */ "包束：已转发=%d，空子包=%d（跳过）",
    /* LT_BSERVER_03    */ "假服务器：收到 %s（状态=%d）",
    /* LT_BSERVER_04    */ "假服务器：意图 -> 状态查询",
    /* LT_BSERVER_05    */ "假服务器：意图 -> 登录",
    /* LT_STATUS_02     */ "状态查询：响应初始化失败，正在关闭查询",
    /* LT_STATUS_03     */ "状态查询：已回复 MOTD '%s'",
    /* LT_BSERVER_06    */ "假服务器：已回复 Pong(%lld)",
    /* LT_LOGIN_01      */ "登录确认：缺少配置阶段绑定；正在关闭 B",
    /* LT_LOGIN_02      */ "登录确认：缺少 select-known-packs 绑定；跳过",
    /* LT_BSERVER_07    */ "假服务器：B 已确认登录；配置阶段开始",
    /* LT_BSERVER_08    */ "假服务器：B 已选择已知数据包；注册表=%d，结束配置阶段",
    /* LT_MID_LOGIN_01  */ "登录中段：B 已确认世界快照；控制权交给 B",
    /* LT_PLAY_01       */ "游戏阶段：按策略丢弃 B->A %s（累计=%u）",
    /* LT_DUMP_11       */ "转储[%s] 声明字段 %d 个：",
    /* LT_DUMP_12       */ "转储[%s]   %s %s = %s",
    /* LT_FORWARD_01    */ "转发：跳过数据包（%s）",
    /* LT_FORWARD_02    */ "转发：跳过数据包（非标准异常）",
    /* LT_A_01          */ "A->标签：已缓存 ClientboundUpdateTagsPacket",
    /* LT_POLICY_01     */ "策略：已丢弃 %lld 个数据包（TwinProxy.json 规则，类型=%s）",
    /* LT_POLICY_02     */ "策略：重写规则需要 B 端 NoopBridge（A 端没有）；降级为丢弃（类型=%s）",
    /* LT_POLICY_03     */ "策略：重写失败，改为丢弃 类型=%s",
    /* LT_POLICY_04     */ "策略：已将 %lld 个数据包改写为空包（规则，类型=%s）",
    /* LT_FWD_01        */ "转发：已转发 %lld 个数据包（抽样计数）",
    /* LT_MID_LOGIN_02  */ "登录中段：实时包缓冲已耗尽；快照取消",
    /* LT_BSERVER_09    */ "假服务器：在 A 的首个游戏阶段数据包时启用延迟的游戏阶段编解码器",
    /* LT_SLOW_01       */ "转发缓慢：%.1f 毫秒 %s",
    /* LT_CLAIM_01      */ "接管：%s -> %s",
    /* LT_INPUTLOCK_01  */ "输入锁：A 窗口已设置 WS_EX_NOACTIVATE + KILLFOCUS（输入已禁用，由 B 操控玩家）",
    /* LT_INPUTLOCK_02  */ "输入锁：A 窗口已恢复（输入已重新启用）",
    /* LT_DUMP_13       */ "[关闭A] 未缓存目标 A 连接，无需关闭",
    /* LT_DUMP_14       */ "[关闭A] Connection.channel 为空（尚未 channelActive？）",
    /* LT_DUMP_15       */ "[关闭A] 已直接关闭 A 通往远端服务器的 netty 通道",
    /* LT_DLL_01        */ "TwinProxy DLL v1.3.6.9 已加载（构建 %s %s）",
    /* LT_BSERVER_10    */ "假服务器：正在定义 Java 绑定（init/handler/refs）",
    /* LT_BSERVER_11    */ "假服务器：绑定就绪=%d",
    /* LT_BSERVER_12    */ "假服务器：正在调用 bindServer",
    /* LT_BSERVER_13    */ "假服务器：bindServer 结果=%d",
    /* LT_BSERVER_14    */ "假服务器：已绑定；正在启动局域网广播",
    /* LT_BSERVER_15    */ "假服务器：正在对 A 施加输入锁",
    /* LT_BSERVER_16    */ "假服务器：安装完成",
    /* LT_MID_LOGIN_03  */ "登录中段：快照失败或超时；B 已关闭，控制权仍归 A",
    /* LT_STOP_06       */ "STOP：清理未完成；剩余任务结束前禁止重新激活",
    /* LT_STOP_07       */ "STOP：B 已断开；监听、局域网广播与事件循环已停止；A 保留",
    /* LT_DUMP_16       */ "[主线程门控] Minecraft 类加载器不可用",
    /* LT_DUMP_17       */ "[主线程门控] Minecraft 类不可用",
    /* LT_DUMP_18       */ "[主线程门控] Minecraft getInstance/execute 查找失败",
    /* LT_DUMP_19       */ "[主线程门控] 创建 Minecraft 门控任务失败",
    /* LT_DUMP_20       */ "[主线程门控] 任务 %s 已投到 A 的渲染线程",
    /* LT_BSERVER_17    */ "假服务器：目标 A 连接 = %p",
    /* LT_MID_SESSION_01 */ "会话中段：connection.channel 为空",
    /* LT_MID_SESSION_02 */ "会话中段：channel.pipeline() 为空",
    /* LT_MID_SESSION_03 */ "会话中段：已捕获 A 的实时 Connection 并挂载中继（A 已在游戏内）",
    /* LT_SNAPSHOT_01   */ "快照：已取得边界锁",
    /* LT_SNAPSHOT_02   */ "快照：边界锁 2 秒后仍被占用,降级快照，未清空待发送队列",
    /* LT_MIRROR_02     */ "镜像：已缓存 A 的真实 UUID，用于 TAB 列表镜像",
    /* LT_TEAM_01       */ "队伍镜像：已缓存 A 的名称 = '%s'",
    /* LT_SELF_01       */ "自身信息：已跳过（网易 PlayerInfoUpdate 编解码器不兼容）",
    /* LT_MID_LOGIN_04  */ "登录中段：B 的写入水位已提高到 512MB/1GB",
    /* LT_DUMP_21       */ "  [%s] 字段 %s = %s（%s%s）",
    /* LT_DUMP_22       */ "    [%s] 键[%d] = %s",
    /* LT_DUMP_23       */ "  [%s] %s：映射表",
    /* LT_DUMP_24       */ "    [%s] %s -> %s",
    /* LT_DUMP_25       */ "  [%s] %s：集合",
    /* LT_DUMP_26       */ "    [%s] 元素[%d] = %s",
    /* LT_DUMP_27       */ "  [%s] %s：%s（继续深入）",
    /* LT_DUMP_28       */ "  [%s] %s：%s",
    /* LT_DUMP_29       */ "  [%s] %s：空",
    /* LT_MID_LOGIN_05  */ "登录中段：目标/Minecraft 不可用（mc=%p target=%p）",
    /* LT_MID_LOGIN_06  */ "登录中段：捕获失败（captured=false）",
    /* LT_MID_LOGIN_07  */ "登录中段：捕获成功但残留未处理的 JNI 异常",
    /* LT_MID_LOGIN_08  */ "登录中段：分发互斥锁等待 %lld 毫秒",
    /* LT_MID_LOGIN_09  */ "登录中段：写入看门狗在 %zu/%zu 个包处超时（已耗时=%lld 毫秒）；中止本批写入",
    /* LT_MID_LOGIN_10  */ "登录中段：第 %zu/%zu 个包写入失败（已耗时=%lld 毫秒）",
    /* LT_MID_LOGIN_11  */ "登录中段：已写入 %zu/%zu 个包（已耗时=%lld 毫秒）",
    /* LT_MID_LOGIN_12  */ "登录中段：写入阶段中止（stopping=%d handoff=%d）",
    /* LT_MID_LOGIN_13  */ "登录中段：快照排队包=%d，耗时=%lld 毫秒",
    /* LT_LOGIN_03      */ "登录：没有 hello.name 字段",
    /* LT_LOGIN_04      */ "登录：hello.name 为空",
    /* LT_LOGIN_05      */ "登录：B 提交的名称='%s'",
    /* LT_LOGIN_06      */ "登录：已计算离线 UUID",
    /* LT_LOGIN_07      */ "登录：没有 GameProfile 构造函数",
    /* LT_LOGIN_08      */ "登录：没有 LoginFinished 构造函数",
    /* LT_LOGIN_09      */ "登录：已向 B 发送登录完成包",
    /* LT_LOGIN_10      */ "登录：等待 B 的登录确认 -> 进入配置阶段",
    /* LT_LOGIN_11      */ "登录：B 已结束配置，但 A 尚未进入游戏阶段；游戏阶段编解码器延迟启用",
    /* LT_LOGIN_12      */ "登录：协议已切换到游戏阶段（编解码器取自 A）",
    /* LT_LOGIN_13      */ "登录：会话中段,依 A 的状态为 B 重建登录流程",
    /* LT_MID_LOGIN_14  */ "登录中段：重建失败；关闭 B，而不是进入空的游戏阶段",
    /* LT_MID_LOGIN_15  */ "登录中段：快照刷出 %zu 个包：%s",
    /* LT_MID_LOGIN_16  */ "登录中段：快照已发送；等待 B 的初始化确认",
    /* LT_LOGIN_14      */ "登录：B 已进入游戏阶段（空世界）；已释放 A 的渲染线程,A 随后连接，其实时加入流将供 B 使用",
    /* LT_REGISTRY_01   */ "注册表：%s %s",
    /* LT_REGISTRY_02   */ "注册表：过滤命名空间=%s -> %s",
    /* LT_REGISTRY_03   */ "注册表：收集器回调异常",
    /* LT_REGISTRY_04   */ "注册表：扫描 %d 个注册表取标签（保留=%d）",
    /* LT_REGISTRY_05   */ "注册表：已向 B 发送 A 的标签（来自 %d 个注册表）",
    /* LT_REGISTRY_06   */ "注册表：Minecraft 类加载器不可用",
    /* LT_REGISTRY_07   */ "注册表：收集器类不可用",
    /* LT_REGISTRY_08   */ "注册表：已转发 A 缓存的标签到 B",
    /* LT_REGISTRY_09   */ "注册表：已向 B 流式发送 %d 个注册表数据包",
    /* LT_TEAMS_01      */ "队伍：%s",
    /* LT_BSERVER_18    */ "假服务器：正在提取 A 的连接编解码器用于透传",
    /* LT_BSERVER_19    */ "假服务器：已提取 A 的游戏阶段 ProtocolInfo（上行=%p 下行=%p）",
    /* LT_BSERVER_20    */ "假服务器：为入站通道初始化 ch=%p",
    /* LT_BSERVER_21    */ "假服务器：B 通道已设置 TCP_NODELAY",
    /* LT_PIPELINE_01   */ "  pipeline() 失败",
    /* LT_SPLITTER_01   */ "  分隔器不可用；正在关闭通道",
    /* LT_INCOMING_01   */ "  入站通道已就绪；等待状态查询或登录意图",
    /* LT_INITCHANNEL_01 */ "initChannel 异常：%s",
    /* LT_INITCHANNEL_02 */ "initChannel 未知异常",
    /* LT_BSERVER_22    */ "假服务器：B 通道已激活",
    /* LT_BSERVER_23    */ "假服务器：B 通道已断开",
    /* LT_BSERVER_24    */ "假服务器：B 已离开；会话中段,保持 A 的连接不动，A 恢复操控",
    /* LT_CHANNELINACTIVE_01 */ "channelInactive 异常：%s",
    /* LT_CHANNELINACTIVE_02 */ "channelInactive 未知异常",
    /* LT_DUMP_30       */ "[主线程门控] 已释放（已连接=%d 已取消=%d）",
    /* LT_DUMP_31       */ "[主线程门控] 门控执行异常",
    /* LT_CHANNELREAD_01 */ "channelRead 异常：%s",
    /* LT_CHANNELREAD_02 */ "channelRead 未知异常",
    /* LT_BSERVER_25    */ "假服务器：ServerChannelInit 已定义为 %s",
    /* LT_BSERVER_26    */ "假服务器：BSideHandler 已定义为 %s",
    /* LT_BSERVER_27    */ "假服务器：A 主线程门控已定义为 %s",
    /* LT_LAN_01        */ "局域网：正在广播 MOTD '%s'，端口 %d",
    /* LT_LAN_02        */ "局域网：广播不可用；直连方式仍可用",
    /* LT_BSERVER_28    */ "假服务器/绑定：正在加载 netty 类",
    /* LT_BSERVER_29    */ "假服务器/绑定：netty 类缺失（%d %d %d %d）",
    /* LT_BSERVER_30    */ "假服务器/绑定：正在创建事件循环与引导器",
    /* LT_BSERVER_31    */ "假服务器：已绑定 0.0.0.0:25565（全部网卡，局域网可用）",
    /* LT_STATUS_04     */ "状态查询：无法分配本地帧",
    /* LT_STATUS_05     */ "状态查询：%s 响应已就绪，TwinProxy MOTD",
    /* LT_STATUS_06     */ "状态查询：响应构建失败于 %s",
    /* LT_NATIVE_01     */ "Native_onChannelActive 已触发：conn=%p ctx=%p",
    /* LT_NATIVE_02     */ "Native_onChannelActive 返回",
    /* LT_ONCHANNELACTIVE_01 */ "onChannelActive 异常：%s",
    /* LT_ONCHANNELACTIVE_02 */ "onChannelActive 未知异常",
    /* LT_SNAPSHOT_03   */ "快照：开始抓取",
    /* LT_SNAPSHOT_04   */ "快照：堆总量=%lldMB 空闲=%lldMB",
    /* LT_SNAPSHOT_05   */ "快照：堆诊断失败：%s",
    /* LT_SNAPSHOT_06   */ "快照：堆诊断失败（非标准 C++ 异常）",
    /* LT_SNAPSHOT_07   */ "快照：[1] 读取连接/世界/玩家",
    /* LT_SNAPSHOT_08   */ "快照：[2] 连接已匹配，读取世界/玩家/游戏模式",
    /* LT_SNAPSHOT_09   */ "快照：[3] 读取注册表与玩家坐标",
    /* LT_SNAPSHOT_10   */ "快照：[4] 读取区块存储",
    /* LT_SNAPSHOT_11   */ "快照：[5] 登录包与时间包已构建（视距=%d cx=%d cz=%d）",
    /* LT_SNAPSHOT_12   */ "快照：[5b] 构建玩家信息动作枚举集",
    /* LT_SNAPSHOT_13   */ "快照：迭代看门狗触发（>%llu 毫秒）,在 %d 处截断，保证 A 不卡顿",
    /* LT_SNAPSHOT_14   */ "快照：迭代在 %d 处截断（集合过大，保证 A 不卡顿）",
    /* LT_SNAPSHOT_15   */ "快照：跳过元素（%s）",
    /* LT_SNAPSHOT_16   */ "快照：跳过元素（非标准异常）",
    /* LT_SNAPSHOT_17   */ "快照：迭代进度=%d",
    /* LT_SNAPSHOT_18   */ "快照：[5c] 开始收集玩家信息条目",
    /* LT_SNAPSHOT_19   */ "快照：[5c-1] 在线玩家=%d 列表=%d",
    /* LT_SNAPSHOT_20   */ "快照：[5c] 玩家 #%d/%d 获取档案失败",
    /* LT_SNAPSHOT_21   */ "快照：[5c] 玩家 #%d/%d 获取 ID 失败",
    /* LT_SNAPSHOT_22   */ "快照：[5c] 玩家 #%d/%d 获取游戏模式失败",
    /* LT_SNAPSHOT_23   */ "快照：[5c] 玩家 #%d/%d 条目构造失败",
    /* LT_SNAPSHOT_24   */ "快照：[5c] 玩家信息条目成功=%d/%d",
    /* LT_SNAPSHOT_25   */ "快照：[5d] 玩家信息更新已跳过（网易构造函数会卡死；B 从实时流获取玩家）",
    /* LT_SNAPSHOT_26   */ "快照：[6] 玩家信息已跳过",
    /* LT_SNAPSHOT_27   */ "快照：[7] 队伍处理完成，扫描 %d 个区块",
    /* LT_SNAPSHOT_28   */ "快照：[7b] 已扫描区块=%d",
    /* LT_SNAPSHOT_29   */ "快照：跳过区块 %d（%s）",
    /* LT_SNAPSHOT_30   */ "快照：跳过区块 %d（非标准异常）",
    /* LT_SNAPSHOT_31   */ "快照：玩家所在区块未加载；重试 %d",
    /* LT_SNAPSHOT_32   */ "快照：警告：多次重试后玩家所在区块仍未加载",
    /* LT_SNAPSHOT_33   */ "快照：[8] 区块=%d",
    /* LT_SNAPSHOT_34   */ "快照：[8b] 实体快照已跳过（网易 entitiesForRendering 会卡死）",
    /* LT_SNAPSHOT_35   */ "快照：[9] 实体已跳过",
    /* LT_SNAPSHOT_36   */ "快照：[10] 玩家状态包已跳过（网易构造函数有卡死风险）",
    /* LT_MID_LOGIN_17  */ "登录中段：native 快照 区块=%d 数据包=%zu 坐标=%.2f,%.2f,%.2f",
    /* LT_SNAPSHOT_37   */ "快照：线程已启动（已取消=%d）",
    /* LT_SNAPSHOT_38   */ "快照：边界已取得；正在抓取 A 的状态",
    /* LT_SNAPSHOT_39   */ "快照：已跳过（回调=%d 已取消=%d）",
    /* LT_MID_LOGIN_18  */ "登录中段：native 快照失败：%s",
    /* LT_MID_LOGIN_19  */ "登录中段：native 快照失败（非标准 C++ 异常）",
    /* LT_LOGIN_15      */ "登录/原始：出生点信息不可用；回退到编码器路径",
    /* LT_LOGIN_16      */ "登录十六进制：%s",
    /* LT_LOGIN_17      */ "登录十六进制：共 %d 字节",
    /* LT_LOGIN_18      */ "登录/原始：所有 ByteBuf 分配路径均失败；中止原始登录",
    /* LT_LOGIN_19      */ "登录/原始：已写入 %d 字节原始数据（维度类型 ID 取自注册表）",
    /* LT_SNAPSHOT_40   */ "快照写入失败，原因：%s",
    /* LT_SNAPSHOT_41   */ "快照写入失败：%s",
    /* LT_SNAPSHOT_42   */ "快照写入失败（非标准 C++ 异常）",
    /* LT_LOGIN_20      */ "传送/原始：已写入 %d 字节原始数据（传送 ID=%d 坐标=%.2f,%.2f,%.2f）",
    /* LT_LOGIN_21      */ "状态事件/原始：已写入 %d 字节原始数据（game_state_change 原因=13 地形加载开始）",
    /* LT_BLOCKDUMP_01  */ "方块表导出：已导出 %d 条（注册表共 %d 条）-> %s",
    /* LT_BLOCKDUMP_02  */ "方块表导出失败，阶段：%s",
    /* LT_BLOCKDUMP_03  */ "方块表导出：开始（正在读取 BLOCK_STATE_REGISTRY）",
    /* LT_LOGIN_22      */ "登录包：维度类型 holder id=%d（%s）",
    /* LT_STOP_08       */ "停止：清理连续 5 次未成功，本轮放弃重试（保持未激活）",
    /* LT_ANTIDEBUG_01  */ "反调试：软信号掩码=0x%X 已忽略（硬信号命中=%d）",
    /* LT_ANTIDEBUG_02  */ "反调试：当前线程已对调试器隐藏（返回=0x%lX）",
    /* LT_INTEGRITY_03  */ "完整性：编译期基线校验结果=%s（内存=0x%08lX 期望=0x%08lX）",
    /* LT_INTEGRITY_04  */ "完整性：映像内无编译期基线,开发构建，启动校验已跳过",
    /* LT_INTEGRITY_05  */ "完整性：PE 头抹除结果=%s（基址=%p 长度=%lu）",
/* LT_MID_LOGIN_20  */ "登录中段：实流包已丢弃（%s）累计=%u",
/* LT_MID_LOGIN_21  */ "登录中段：快照 flush 超 3000ms 截断，已 flush=%d/%d",
/* LT_MID_LOGIN_22  */ "登录中段：原始包重发第 %d 轮（握手状态=%d）",
/* LT_MID_LOGIN_23  */ "传送/原始：写包 future 状态=%d（-2=无方法 -1=无 future 0=失败 1=成功 2=排队）tid=%d",
/* LT_MID_LOGIN_24  */ "登录中段：交接通道 ch=%p 全局=%p",
/* LT_MID_LOGIN_25  */ "假服务器：旧占位通道 %p 已被新连接 %p 顶替",
/* LT_SNAPSHOT_43   */ "快照：[5e] 已用 AllocObject 绕过网易构造发出 PlayerInfoUpdate（%d 条）",
/* LT_SNAPSHOT_44   */ "快照：[5e] PlayerInfoUpdate 绕构造失败：%s",
/* LT_UPLINK_01     */ "模组界面上行：截下 %d 字节",
/* LT_UPLINK_02     */ "上行：处理器已挂到 B 的管道",
/* LT_UPLINK_03     */ "上行：挂到 B 的管道失败"
/* LT_UPLINK_04     */ "模组界面上行：原样转发 %d 字节到 S",
/* LT_UPLINK_05     */ "模组界面上行：透明转发失败，改由 Agent 重发（%d 字节）",
/* LT_ENTCACHE_01   */ "实体补发：已缓存 add_entity id=%d（累计=%d）",
/* LT_ENTCACHE_02   */ "实体补发：已向 B 重放 %d 个实体",
/* LT_ENTCACHE_03   */ "实体补发：类不可用（%s）",
/* LT_ENTCACHE_04   */ "实体补发：其中 %d 个 B 已经收到过，跳过",
};

#endif // TP_USE_ENCRYPTED_TEXTS

const char* TextOf(LogId id) {
    const int i = static_cast<int>(id);
    if (i < 0 || i >= static_cast<int>(LT_COUNT)) return "<invalid log id>";
#if defined(TP_USE_ENCRYPTED_TEXTS)
    // 每条文案一份常驻存储（.bss，不占文件体积）。首次访问解密后长期复用。
    static char s_storeEn[LT_COUNT][256];
    if (s_storeEn[i][0] == '\0') {
        DecodeBlob(kTextsEnc[i], static_cast<unsigned>(i), s_storeEn[i], sizeof(s_storeEn[i]));
    }
    return s_storeEn[i];
#else
    return kTexts[i];
#endif
}

const char* TextOfZh(LogId id) {
    const int i = static_cast<int>(id);
    if (i < 0 || i >= static_cast<int>(LT_COUNT)) return nullptr;
#if defined(TP_USE_ENCRYPTED_TEXTS)
    static char s_storeZh[LT_COUNT][256];
    if (!kTextsZhEnc[i].p) return nullptr;   // 空条目：无译文，LogText 退回英文单行
    if (s_storeZh[i][0] == '\0') {
        DecodeBlob(kTextsZhEnc[i], static_cast<unsigned>(i), s_storeZh[i], sizeof(s_storeZh[i]));
    }
    return s_storeZh[i];
#else
    return kTextsZh[i];
#endif
}

} // namespace logtext

// v1.2.10.1: 读注入器写下的 EXE 目录（%APPDATA%\TwinProxy\exe_dir.txt）。
// 这个 DLL 是释放到 %TEMP% 再反射加载的，GetModuleFileNameA(自身) 拿到的是 Temp，
// 拿不到用户真正存放 EXE 的目录，所以日志落点必须由注入器告知。
static bool LogReadExeDir(char* out, DWORD cap) {
    if (!out || cap == 0) return false;
    out[0] = 0;
    char appdata[MAX_PATH];
    DWORD n = GetEnvironmentVariableA("APPDATA", appdata, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) return false;
    char file[MAX_PATH];
    int f = snprintf(file, sizeof(file), "%s\\TwinProxy\\exe_dir.txt", appdata);
    if (f <= 0 || (size_t)f >= sizeof(file)) return false;
    HANDLE h = CreateFileA(file, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return false;
    char buf[MAX_PATH];
    ZeroMemory(buf, sizeof(buf));
    DWORD rd = 0;
    ReadFile(h, buf, (DWORD)sizeof(buf) - 1, &rd, NULL);
    CloseHandle(h);
    if (rd == 0) return false;
    buf[rd] = 0;
    while (rd > 0 && (buf[rd - 1] == '\r' || buf[rd - 1] == '\n' || buf[rd - 1] == ' ')) {
        buf[--rd] = 0;
    }
    if (!buf[0]) return false;
    lstrcpynA(out, buf, cap);
    return true;
}

// Java 端（Mod/Agent/Renderer）不知道 DLL 装在哪个盘，靠这个文件对齐日志目录。
// 内容就一行绝对路径，读的时候 trim 掉换行。
static void LogWriteDirHint(const char* dir) {
    char appdata[MAX_PATH];
    DWORD n = GetEnvironmentVariableA("APPDATA", appdata, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) return;
    char dirPath[MAX_PATH];
    int d = snprintf(dirPath, sizeof(dirPath), "%s\\TwinProxy", appdata);
    if (d <= 0 || (size_t)d >= sizeof(dirPath)) return;
    CreateDirectoryA(dirPath, NULL);
    char file[MAX_PATH];
    int f = snprintf(file, sizeof(file), "%s\\logs_path.txt", dirPath);
    if (f <= 0 || (size_t)f >= sizeof(file)) return;
    HANDLE fh = CreateFileA(file, GENERIC_WRITE, FILE_SHARE_READ, NULL,
                            CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (fh == INVALID_HANDLE_VALUE) return;
    // Java 端按 UTF-8 读这行，路径里有中文必须先转码，
    // 否则 Mod/渲染器照着 GBK 乱码去拼目录，日志会写到另一个"产物"乱码文件夹
    wchar_t wdir[MAX_PATH];
    char u8[MAX_PATH * 3];
    int wn = MultiByteToWideChar(CP_ACP, 0, dir, -1, wdir, MAX_PATH);
    int un = wn > 0 ? WideCharToMultiByte(CP_UTF8, 0, wdir, -1, u8, sizeof(u8), NULL, NULL) : 0;
    const char* data = un > 0 ? u8 : dir;
    DWORD len = (DWORD)(un > 0 ? un - 1 : (int)strlen(dir));
    DWORD wrote = 0;
    WriteFile(fh, data, len, &wrote, NULL);
    CloseHandle(fh);
}

// 日志输出实现（v1.1.6.7 从 env.cpp 整体迁入）：时间戳 + SRW 线程锁 +
static void LogToVImpl(const char* fmt, va_list ap_src, const char* prefix) {
    static SRWLOCK lock = SRWLOCK_INIT;
    AcquireSRWLockExclusive(&lock);

    static HANDLE h = INVALID_HANDLE_VALUE;
    static bool   tried = false;
    // v1.0.8.2: 记录首次成功打开的实际日志路径,轮转必须沿用同一路径，
    // 否则 fallback 链不同分支会跳变（如 APPDATA 分支轮转后跳到 C:\）
    static char   s_curPath[MAX_PATH] = { 0 };
    if (!tried) {
        tried = true;

        auto tryOpen = [](const char* path) -> HANDLE {
            if (!path || !*path) return INVALID_HANDLE_VALUE;
            return CreateFileA(path, FILE_APPEND_DATA,
                               FILE_SHARE_READ | FILE_SHARE_WRITE,
                               NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
        };
        char buf[MAX_PATH];

        if (h == INVALID_HANDLE_VALUE) {
            // 1) 环境变量显式指定日志目录（最高优先，便于部署定制）
            const char* envDir = getenv("TWINPROXY_LOG_DIR");
            // v1.1.9.1: wsprintfA 不检查目标长度，TWINPROXY_LOG_DIR 由外部决定长度，
            // 超长时直接写穿 buf[MAX_PATH]（栈溢出）。改成 snprintf 并显式判是否放得下。
            if (envDir && *envDir) {
                CreateDirectoryA(envDir, NULL);
                int n = snprintf(buf, sizeof(buf), "%s\\TwinProxy.log", envDir);
                if (n > 0 && (size_t)n < sizeof(buf)) {
                    h = tryOpen(buf);
                }
            }
        }

        if (h == INVALID_HANDLE_VALUE) {
            // v1.2.10.1: 日志落"注入器 EXE 同目录\Logs"，并把该目录写给 Java 端
            char exeDir[MAX_PATH];
            if (LogReadExeDir(exeDir, sizeof(exeDir))) {
                int d2 = snprintf(buf, sizeof(buf), "%s\\Logs", exeDir);
                if (d2 > 0 && (size_t)d2 < sizeof(buf)) {
                    CreateDirectoryA(buf, NULL);
                    LogWriteDirHint(buf);
                    int f3 = snprintf(buf, sizeof(buf), "%s\\Logs\\TwinProxy.log", exeDir);
                    if (f3 > 0 && (size_t)f3 < sizeof(buf)) {
                        h = tryOpen(buf);
                    }
                }
            }
        }

        if (h == INVALID_HANDLE_VALUE) {
            // 2) 约定：注入器写 %APPDATA%\TwinProxy\paths.ini → <项目根>\logs
            char root[MAX_PATH];
            // v1.1.9.1: 同上的长度问题,root 本身就可能顶满 MAX_PATH，
            // "%s\\logs\\TwinProxy.log" 再拼上去必然写穿 buf。
            if (GetProjectRoot(root, sizeof(root))) {
                int d = snprintf(buf, sizeof(buf), "%s\\logs", root);
                if (d > 0 && (size_t)d < sizeof(buf)) {
                    CreateDirectoryA(buf, NULL);
                    int f2 = snprintf(buf, sizeof(buf), "%s\\logs\\TwinProxy.log", root);
                    if (f2 > 0 && (size_t)f2 < sizeof(buf)) {
                        h = tryOpen(buf);
                    }
                }
            }
        }

        if (h == INVALID_HANDLE_VALUE) {
            const char* appdata = getenv("APPDATA");
            if (appdata && strlen(appdata) + 32 < MAX_PATH) {
                lstrcpynA(buf, appdata, MAX_PATH);
                lstrcatA(buf, "\\.minecraft\\proxy.log");
                h = tryOpen(buf);
            }
        }

        if (h == INVALID_HANDLE_VALUE) {
            char tmp[MAX_PATH];
            DWORD n = GetTempPathA(MAX_PATH, tmp);
            if (n > 0 && n < MAX_PATH - 24) {
                lstrcatA(tmp, "TwinProxy.log");
                lstrcpynA(buf, tmp, MAX_PATH);
                h = tryOpen(buf);
            }
        }

        if (h == INVALID_HANDLE_VALUE) {
            lstrcpynA(buf, "C:\\TwinProxy.log", MAX_PATH);
            h = tryOpen(buf);
        }

        if (h != INVALID_HANDLE_VALUE) {
            lstrcpynA(s_curPath, buf, MAX_PATH);  // 记住实际日志文件（tryOpen 成功时 buf 即路径）
        }
    }

    if (h != INVALID_HANDLE_VALUE) {
        // v1.0.7.5: 日志轮转,超过 10MB 时改名 TwinProxy.old.log 重开，防无限增长
        LARGE_INTEGER fsize;
        if (GetFileSizeEx(h, &fsize) && fsize.QuadPart > 10LL * 1024 * 1024) {
            // v1.0.8.2: 轮转一律沿用首次打开的实际路径（s_curPath），不再重新解析
            if (!s_curPath[0]) lstrcpynA(s_curPath, "C:\\TwinProxy.log", MAX_PATH);
            char old[MAX_PATH];
            // v1.1.9.1: s_curPath 可能顶到 MAX_PATH-1，lstrcpynA 之后再 lstrcatA(".old.log")
            // 会越过 old[] 末尾。这里先给后缀留 9 字节（".old.log" 8 + 结尾 0）。
            lstrcpynA(old, s_curPath, MAX_PATH - 9);
            lstrcatA(old, ".old.log");
            // v1.0.8.7: MoveFileEx 可能被占用句柄拒绝（Web 面板以 FileShare 打开日志时
            // 不含 FILE_SHARE_DELETE）。失败时保持旧句柄继续追加，日志不丢；
            // 此前实现会先 CloseHandle 再改名，失败后 h 永久 INVALID，后续日志全部静默丢失。
            if (MoveFileExA(s_curPath, old, MOVEFILE_REPLACE_EXISTING)) {
                CloseHandle(h);
                h = CreateFileA(s_curPath, FILE_APPEND_DATA,
                                FILE_SHARE_READ | FILE_SHARE_WRITE,
                                NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
            }
        }

        char msg[1200];
        va_list ap;
        va_copy(ap, ap_src);
        SYSTEMTIME st;
        GetLocalTime(&st);
        int base = snprintf(msg, sizeof(msg),
                            "[%04d-%02d-%02d %02d:%02d:%02d.%03d] ",
                            st.wYear, st.wMonth, st.wDay,
                            st.wHour, st.wMinute, st.wSecond, st.wMilliseconds);
        // v1.1.9.1: base 超出范围时 sizeof(msg)-base-2 会无符号下溢成巨大值，
        // 等于让 vsnprintf 随便写。这里先夹紧。
        if (base < 0) base = 0;
        if (base > static_cast<int>(sizeof(msg)) - 2) base = static_cast<int>(sizeof(msg)) - 2;
        if (prefix && *prefix && base < static_cast<int>(sizeof(msg)) - 2) {
            int pn = snprintf(msg + base, sizeof(msg) - base, "%s", prefix);
            if (pn > 0) base += pn;
            if (base > static_cast<int>(sizeof(msg)) - 2) base = static_cast<int>(sizeof(msg)) - 2;
        }
        vsnprintf(msg + base, sizeof(msg) - base - 2, fmt, ap);
        va_end(ap);
        size_t len = strlen(msg);
        if (len < sizeof(msg) - 2) {
            msg[len++] = '\r';
            msg[len++] = '\n';
        }

        DWORD wrote = 0;
        WriteFile(h, msg, (DWORD)len, &wrote, NULL);
    }
    ReleaseSRWLockExclusive(&lock);
}

void LogToV(const char* fmt, va_list ap_src) {
    LogToVImpl(fmt, ap_src, nullptr);
}

// v1.1.6.9: 日志语言模式 -
//   TWINPROXY_LOG_LANG=dual（默认）英文原文 + 中文译文两行
//   =en 仅英文（旧行为，日志体积最小）；=zh 仅中文
static int LogLangMode() {
    static int mode = -1;   // 0=dual 1=en 2=zh
    if (mode < 0) {
        const char* v = getenv("TWINPROXY_LOG_LANG");
        if (v && (_stricmp(v, "zh") == 0 || _stricmp(v, "cn") == 0)) mode = 2;
        else if (v && _stricmp(v, "en") == 0) mode = 1;
        else mode = 0;
    }
    return mode;
}

void LogText(logtext::LogId id, ...) {
    const char* en = logtext::TextOf(id);
    const char* zh = logtext::TextOfZh(id);
    const int mode = LogLangMode();

    va_list ap;
    va_start(ap, id);
    // v1.1.9.1: 原实现先 LogToVImpl(en, ap) 再 va_copy(ap2, ap)。标准里 ap 被消费后
    va_list ap2;
    va_copy(ap2, ap);
    if (mode == 1 || !zh) {
        LogToVImpl(en, ap, nullptr);                       // 仅英文 / 无译文兜底
    } else if (mode == 2) {
        LogToVImpl(zh, ap, nullptr);                       // 仅中文
    } else {
        LogToVImpl(en, ap, nullptr);                       // 双语第一行：英文原文
        LogToVImpl(zh, ap2, "    ");                       // 双语第二行：中文译文（缩进）
    }
    va_end(ap2);
    va_end(ap);
}
