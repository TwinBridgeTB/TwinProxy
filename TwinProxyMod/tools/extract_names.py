# -*- coding: utf-8 -*-
"""Extract intermediary names needed for the TwinProxyPatch Fabric mixin."""
import sys, io, os

# intermediary jar 在客户端 libraries 里，路径按需改或用环境变量 MC_HOME 指过去
_mc = os.environ.get("MC_HOME") or os.path.join(os.environ.get("APPDATA", ""), ".minecraft")
TINY = os.path.join(_mc, "libraries", "net", "fabricmc", "intermediary",
                    "1.21.11", "intermediary-1.21.11.jar")
# read mappings.tiny directly from the jar via zipfile
import zipfile
z = zipfile.ZipFile(TINY)
data = z.read("mappings/mappings.tiny").decode("utf-8")

cls = {}          # official -> intermediary (with / -> .)
meth = {}         # (owner_official, name_official, desc) -> intermediary
field = {}        # (owner_official, name_official, desc) -> intermediary

for line in data.splitlines():
    if not line:
        continue
    parts = line.split("\t")
    if parts[0] == "c":
        # v1: c <inter> <official>
        inter, official = parts[1], parts[2]
        cls[official] = inter.replace("/", ".")
    elif parts[0] == "m":
        # v1: m <owner_inter> <name_inter> <desc_inter> <name_official> <desc_official>
        owner_inter, name_inter, desc_inter, name_off, desc_off = parts[1], parts[2], parts[3], parts[4], parts[5]
        owner_off = None
        for off, i in cls.items():
            if i == owner_inter.replace("/", "."):
                owner_off = off
                break
        if owner_off:
            meth[(owner_off, name_off, desc_off)] = name_inter
    elif parts[0] == "f":
        # v1: f <owner_inter> <name_inter> <desc_inter> <name_official> <desc_official>
        owner_inter, name_inter, desc_inter, name_off, desc_off = parts[1], parts[2], parts[3], parts[4], parts[5]
        owner_off = None
        for off, i in cls.items():
            if i == owner_inter.replace("/", "."):
                owner_off = off
                break
        if owner_off:
            field[(owner_off, name_off, desc_off)] = name_inter

def j(off):
    return cls.get(off, "MISSING:" + off)

def m(owner, name, desc):
    return meth.get((owner, name, desc), "MISSING:%s.%s%s" % (owner, name, desc))

def f(owner, name, desc):
    return field.get((owner, name, desc), "MISSING:%s.%s%s" % (owner, name, desc))

print("== classes ==")
for off in [
    "net.minecraft.client.Minecraft",
    "net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl",
    "net.minecraft.client.multiplayer.RegistryDataCollector",
    "net.minecraft.network.protocol.PacketUtils",
    "net.minecraft.network.protocol.common.ClientCommonPacketListener",
    "net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket",
    "net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener",
    "net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket",
    "net.minecraft.network.protocol.Packet",
    "net.minecraft.network.protocol.PacketListener",
    "net.minecraft.network.Connection",
]:
    print("  %s -> %s" % (off, j(off)))

print("== methods (owner, mojmap, desc) ==")
for key in [
    ("net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl", "handleRegistryData", "(Lnet/minecraft/network/protocol/configuration/ClientboundRegistryDataPacket;)V"),
    ("net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl", "handleUpdateTags", "(Lnet/minecraft/network/protocol/common/ClientboundUpdateTagsPacket;)V"),
    ("net.minecraft.network.protocol.PacketUtils", "ensureRunningOnSameThread", "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/protocol/PacketListener;Lnet/minecraft/client/Minecraft;)V"),
    ("net.minecraft.client.multiplayer.RegistryDataCollector", "appendContents", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/core/RegistryAccess$Frozen;)V"),
    ("net.minecraft.client.multiplayer.RegistryDataCollector", "appendTags", "(Ljava/util/Map;)V"),
    ("net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket", "registry", "()Lnet/minecraft/resources/ResourceKey;"),
    ("net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket", "entries", "()Lnet/minecraft/core/RegistryAccess$Frozen;"),
    ("net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket", "getTags", "()Ljava/util/Map;"),
]:
    print("  %s -> %s" % (key, m(*key)))

print("== fields ==")
for key in [
    ("net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl", "registryDataCollector", "Lnet/minecraft/client/multiplayer/RegistryDataCollector;"),
    ("net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl", "minecraft", "Lnet/minecraft/client/Minecraft;"),
]:
    print("  %s -> %s" % (key, f(*key)))
