# About the antivirus warnings

中文版：[杀软误报说明.md](杀软误报说明.md)

Short version: this is not malware. It does not steal accounts, encrypt your files, drop other software on your machine, or mine crypto with your GPU.

Long version: the EXE will very likely get flagged by Defender, 360, Huorong (火绒) or some share of VirusTotal engines as an "injector", "backdoor" or "riskware". That is not a false alarm caused by a broken scanner. The project genuinely uses the toolkit that malicious software uses, and I would rather spell it out than pretend otherwise.

## Why it gets flagged

**Reflective injection.** The DLL is not loaded with `LoadLibrary`. ReflectiveLoader allocates memory inside the target process, fixes up relocations and calls `DllMain` by hand. Every injector does this. So does every injection-based trojan. Behaviourally there is no difference to tell them apart.

**UPX packing.** The EXE is compressed, so a scanner cannot read the section contents and usually tags it as a packed executable.

**String encryption and API hashing.** Log strings and the names of sensitive APIs are stored as ciphertext, and the imports table contains none of `VirtualAllocEx` or `WriteProcessMemory` — those are resolved at runtime by hash. Same trick as malware, because it evades the same signature scanning.

**Cross-process memory access.** Remapping packet IDs inside netty means writing into another process's memory. From the outside that looks like process injection because it is process injection.

**Window enumeration and window manipulation.** Telling the client apart from a second instance means walking window titles and process paths, and sometimes hiding a window. Screen-recording cheats do the same.

## What it actually does

One target, one DLL. It injects into `javaw.exe` — the NetEase client you are actually playing on — and the payload is `TwinProxy1.21.8.dll`, which translates packets.

Two listeners, both on loopback. `127.0.0.1:25565` for the local relay the game connects to, and `127.0.0.1:60215` for the web dashboard that opens in your browser on startup. Nothing binds to a public interface.

Reads and writes only its own files. Config in `%APPDATA%\TwinProxy\paths.ini` and `TwinProxy.json`, logs under `logs\` in the project root, crash log in the temp directory.

What is not there: no download-and-execute, no `Run` key, no scheduled task, no persistence beyond the packed EXE itself, no file encryption, no exfiltration code.

## Check it yourself

All the source is here. Search it:

```powershell
Get-ChildItem -Recurse -Include *.cpp,*.h,*.java | Select-String 'WinHttp|WinINet|URLDownloadToFile|RegSetValue|schtasks'
```

You should get nothing. If you want to be sure, build it yourself and diff the behaviour against the Release binary. The hashes will differ — different build time, different signature — but if the behaviour matches, nothing was slipped into the release. That is why the build scripts and the hardening pipeline are in the repo too.

## If your scanner blocks it

Do not disable the antivirus wholesale just to run a tool. That is the actually dangerous move.

Look at what it blocked. "Injects into another process" is the product working as designed, so add a folder or program exclusion. "Downloads and runs a payload" or "modifies startup" means the file you have is not from this repository, and you should delete it.

Then report the false positive: Huorong has 误报反馈 in the client, 360 has a file submission form, and you can drop the binary on [VirusTotal](https://www.virustotal.com/) to see which engines fire and under what name. Typically a handful out of seventy flag it, and the labels are generic — `Heur/Injector`, `Trojan.Generic` — rather than a specific family name.

## Disclaimer

Use it against servers you are allowed to connect to, or your own test setup. Whether pointing it at somebody else's server violates their terms of service, and whether you get banned, is your call, not mine.
