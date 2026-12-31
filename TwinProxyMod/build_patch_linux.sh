#!/bin/bash
# TwinProxyPatch Linux 完整构建（复刻 build-fabric.ps1）
# javac -> 字符串加密 -> 打包 -> ProGuard -> Hardener -> 实体资源 -> EC 资源包 -> 核心类加密
set -e
R=/home/user/TwinProxy/TwinProxyMod
JDK=/home/user/jdk21/bin
L=/home/user/TwinProxy/libs
V=1.3.2.9
OUT=$R/out/Patch
STAGE=$R/.build/stage_patch
JAR=$R/TwinProxyPatch-$V.jar
CP="$L/client-1.21.11-intermediary.jar:$L/dep/*"
ASM=$R/tools/asm-9.7.jar
ASMT=$R/tools/asm-tree-9.7.jar

cd $R

echo "==> 1/8 干净编译"
rm -rf $OUT; mkdir -p $OUT
python3 - <<'PY' > /tmp/srcs.txt
import re,io
s=io.open('/home/user/TwinProxy/TwinProxyMod/build-fabric.ps1',encoding='utf-8-sig',errors='replace').read()
for x in re.findall(r'"\$root\\(Src\\[^"]+\.java)"', s):
    print('/home/user/TwinProxy/TwinProxyMod/'+x.replace('\\','/'))
PY
$JDK/javac -J-Dstdout.encoding=UTF-8 --release 21 -encoding UTF-8 -proc:none -XDstringConcat=inline \
  -cp "$CP" -d $OUT @/tmp/srcs.txt 2>&1 | grep -vE "^Note:" || true
echo "    class: $(find $OUT -name '*.class' | wc -l)"

echo "==> 2/8 字符串加密"
rm -rf $R/.build/stringenc; mkdir -p $R/.build/stringenc
$JDK/javac -J-Dstdout.encoding=UTF-8 -cp $ASM -d $R/.build/stringenc $R/tools/StringEncryptor.java
$JDK/java -cp "$R/.build/stringenc:$ASM" StringEncryptor $OUT $R/.build/StringDecrypt.java
echo "    StringDecrypt.java: $(stat -c%s $R/.build/StringDecrypt.java) B"
$JDK/javac -J-Dstdout.encoding=UTF-8 --release 21 -d $OUT $R/.build/StringDecrypt.java

echo "==> 3/8 打包"
rm -rf $STAGE; mkdir -p $STAGE/META-INF
printf 'Manifest-Version: 1.0\r\nCreated-By: TwinProxy build\r\n\r\n' > $STAGE/META-INF/MANIFEST.MF
cp $R/Src/Patch/fabric.mod.json $STAGE/fabric.mod.json
cp $R/Src/Patch/mixins.twinproxypatch.json $STAGE/mixins.twinproxypatch.json
cp $R/Src/Patch/pack.mcmeta $STAGE/pack.mcmeta
cp -r $OUT/* $STAGE/
rm -f $JAR
$JDK/jar cfm $JAR $STAGE/META-INF/MANIFEST.MF -C $STAGE .
echo "    jar: $(stat -c%s $JAR) B"

echo "==> 4/8 ProGuard 混淆"
{
  echo "-injars $JAR"
  echo "-outjars $JAR.obf.jar"
  echo "-libraryjars /home/user/jdk21/jmods/java.base.jmod"
  echo "-libraryjars $L/client-1.21.11-intermediary.jar"
  for j in $L/dep/*.jar; do echo "-libraryjars $j"; done
  echo "-dontwarn"
  echo "-dontnote"
  cat $R/proguard-fabric.pro
} > $R/.build/pg.pro
$JDK/java -jar $R/tools/proguard-7.4.2/lib/proguard.jar @$R/.build/pg.pro 2>&1 | grep -viE "^warning|^note" | tail -3 || true
[ -f $JAR.obf.jar ] || { echo "ProGuard 未产出"; exit 1; }
mv -f $JAR.obf.jar $JAR

echo "==> 5/8 BytecodeHardener"
rm -rf $R/.build/hardener; mkdir -p $R/.build/hardener
$JDK/javac -J-Dstdout.encoding=UTF-8 -cp "$ASM:$ASMT" -d $R/.build/hardener $R/tools/BytecodeHardener.java
$JDK/java -Dstdout.encoding=UTF-8 -cp "$R/.build/hardener:$ASM:$ASMT" BytecodeHardener $JAR $JAR.hard.jar "com/twinproxypatch/TwinProxyPatch"
[ -f $JAR.hard.jar ] || { echo "Hardener 未产出"; exit 1; }
mv -f $JAR.hard.jar $JAR

echo "==> 6/8 追加实体资源"
AS=$R/.build/assets_patch; rm -rf $AS
mkdir -p $AS/assets/twinproxypatch/geo $AS/assets/twinproxypatch/anim $AS/assets/twinproxypatch/textures/entity
S=$R/Src/Renderer/assets/twinproxypatch
cp $S/geo/*.json $AS/assets/twinproxypatch/geo/ 2>/dev/null || true
[ -d $S/anim ] && cp $S/anim/*.json $AS/assets/twinproxypatch/anim/ 2>/dev/null || true
cp $S/textures/entity/*.png $AS/assets/twinproxypatch/textures/entity/ 2>/dev/null || true
echo "    geo=$(ls $AS/assets/twinproxypatch/geo | wc -l) tex=$(ls $AS/assets/twinproxypatch/textures/entity | wc -l)"
$JDK/jar uf $JAR -C $AS .

echo "==> 7/8 追加 EC 资源包"
RS=$R/.build/assets_res_patch; rm -rf $RS; mkdir -p $RS
NS="ec easecation garden_pot park_plus plants crafting_stations pixelmon_storages workshop_six gachamachine elitecreatures nogs_menagerie christmas_pack_fur bedrockloader"
N=0
for ns in $NS; do
  if [ -d "/home/user/TwinProxy/Res/assets/$ns" ]; then
    mkdir -p $RS/assets/$ns
    cp -r "/home/user/TwinProxy/Res/assets/$ns"/* $RS/assets/$ns/ 2>/dev/null || true
    N=$((N+1))
  fi
done
echo "    命名空间=$N 文件=$(find $RS -type f | wc -l)"
$JDK/jar uf $JAR -C $RS .

echo "==> 8/8 核心类加密"
python3 $R/tools/enc_classes.py $JAR "com.twinproxypatch.TranslationC" "com.twinproxypatch.policy.McMapperC"

echo "==> 完成: $JAR ($(stat -c%s $JAR) B, $(unzip -l $JAR | tail -1 | awk '{print $2}') 条目)"
