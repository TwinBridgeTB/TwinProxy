#!/bin/bash
# TwinProxyAgent 完整构建：javac + 字符串加密 + FixFrames + jar + ProGuard + Hardener + 核心类加密
set -e
R=/home/user/TwinProxy/TwinProxyMod
JDK=/home/user/jdk21/bin
L=/home/user/TwinProxy/libs
V=$(cat $R/version.txt | tr -d '\r\n\357\273\277')
OUT=$R/out/Agent
STAGE=$R/.build/agent-stage
JAR=$R/TwinProxyAgent-$V.jar
ASM="$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar"

CP="$L/client-1.21.11-intermediary.jar"
for j in $L/dep/*.jar; do CP="$CP:$j"; done
CP="$CP:$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar"

echo "==> 版本 $V"
rm -rf $OUT $STAGE
mkdir -p $OUT $STAGE/META-INF

echo "==> 1/7 javac"
python3 - <<'PY' > /tmp/asrcs.txt
import re
s=open('/home/user/TwinProxy/TwinProxyMod/build-agent.ps1',encoding='utf-8-sig').read()
for x in re.findall(r'"\$root\\(Src\\[^"]+\.java)"', s):
    print(x.replace('\\','/'))
PY
sed -i 's|^|/home/user/TwinProxy/TwinProxyMod/|' /tmp/asrcs.txt
echo "    源文件: $(wc -l < /tmp/asrcs.txt)"
$JDK/javac --release 21 -proc:none -nowarn -encoding UTF-8 -cp "$CP" -d $OUT @/tmp/asrcs.txt
echo "    class: $(find $OUT -name '*.class' | wc -l)"

echo "==> 2/7 字符串加密"
rm -rf .build/stringenc_a && mkdir -p .build/stringenc_a
$JDK/javac -nowarn -cp "$ASM" -d .build/stringenc_a $R/tools/StringEncryptor.java
rm -f .build/TpxA.java
$JDK/java -cp ".build/stringenc_a:$ASM" StringEncryptor $OUT .build/TpxA.java com.twinproxypatch.agent.TpxA

echo "==> 3/7 编 StringDecrypt + FixFrames"
$JDK/javac --release 21 -proc:none -nowarn -encoding UTF-8 -d $OUT .build/TpxA.java
$JDK/javac -nowarn -cp "$ASM" -d .build/stringenc_a $R/tools/FixFrames.java
$JDK/java -cp ".build/stringenc_a:$ASM" FixFrames "$OUT/com/twinproxypatch/agent/TpxA.class"

echo "==> 4/7 组 stage + 打包"
cp -r $OUT/. $STAGE/
printf 'Manifest-Version: 1.0\r\nPremain-Class: com.twinproxypatch.agent.TwinPatchAgent\r\nAgent-Class: com.twinproxypatch.agent.TwinPatchAgent\r\nCan-Redefine-Classes: true\r\nCan-Retransform-Classes: true\r\n\r\n' > $STAGE/META-INF/MANIFEST.MF
rm -f $JAR
$JDK/jar cfm $JAR $STAGE/META-INF/MANIFEST.MF -C $STAGE .
echo "    $(stat -c%s $JAR) B / $(unzip -l $JAR | grep -c '\.class') class"

echo "==> 5/7 ProGuard"
{
  echo "-injars $JAR"
  echo "-outjars $JAR.obf.jar"
  echo "-libraryjars /home/user/jdk21/jmods/java.base.jmod"
  echo "-libraryjars $L/client-1.21.11-intermediary.jar"
  echo "-libraryjars $R/tools/asm-9.7.jar"
  echo "-libraryjars $R/tools/asm-tree-9.7.jar"
  for j in $L/dep/*.jar; do echo "-libraryjars $j"; done
  cat $R/.build/agent_keep2.pro
} > $R/.build/agent_pg_linux.pro
$JDK/java -jar $R/tools/proguard-7.4.2/lib/proguard.jar @$R/.build/agent_pg_linux.pro 2>&1 | grep -viE "^warning|^note" | tail -3 || true
[ -f $JAR.obf.jar ] || { echo "ProGuard 未产出"; exit 1; }
mv -f $JAR.obf.jar $JAR
echo "    $(stat -c%s $JAR) B / $(unzip -l $JAR | grep -c '\.class') class"

echo "==> 6/7 Hardener"
rm -rf .build/hardener_a && mkdir -p .build/hardener_a
$JDK/javac -nowarn -cp "$ASM" -d .build/hardener_a $R/tools/BytecodeHardener.java
$JDK/java -cp ".build/hardener_a:$ASM" BytecodeHardener $JAR $JAR.hard.jar "com/twinproxypatch/agent/TwinPatchAgent" 2>&1 | tail -2
mv -f $JAR.hard.jar $JAR

echo "==> 7/7 核心类加密"
python3 $R/tools/enc_classes.py $JAR "com.twinproxypatch.TranslationC" "com.twinproxypatch.policy.McMapperC"

echo "==> 完成: $(basename $JAR) $(stat -c%s $JAR) B / $(unzip -l $JAR | tail -1 | awk '{print $2}') 条目 / $(unzip -l $JAR | grep -c '\.class') class"
