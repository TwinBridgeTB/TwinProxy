#!/bin/bash
# TwinProxyPatchRenderer 完整构建（javac + 字符串加密 + Hardener），不做 ProGuard
set -e
R=/home/user/TwinProxy/TwinProxyMod
JDK=/home/user/jdk21/bin
L=/home/user/TwinProxy/libs
V=$(cat $R/version.txt | tr -d '\r\n\357\273\277')
OUT=$R/out/Renderer
STAGE=$R/.build/renderer-stage
JAR=$R/TwinProxyPatchRenderer-$V.jar
RR=$R/Src/Renderer

CP="$L/client-1.21.11-intermediary.jar"
for j in $L/dep/*.jar; do CP="$CP:$j"; done

echo "==> 版本 $V"
rm -rf $OUT $STAGE
mkdir -p $OUT $STAGE

echo "==> 1/6 javac"
find $RR -name '*.java' ! -name 'StringDecrypt.java' > /tmp/rsrcs.txt
$JDK/javac -proc:none -nowarn -encoding UTF-8 -cp "$CP" -d $OUT @/tmp/rsrcs.txt
echo "    class: $(find $OUT -name '*.class' | wc -l)"

echo "==> 2/6 字符串加密"
rm -rf .build/str_r && mkdir -p .build/str_r
$JDK/javac -nowarn -encoding UTF-8 -cp "$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar" -d .build/str_r $R/tools/StringEncryptor.java
$JDK/java -cp ".build/str_r:$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar" StringEncryptor $OUT $RR/com/twinproxypatchrenderer/StringDecrypt.java com.twinproxypatchrenderer.StringDecrypt
echo "    生成 $(wc -l < $RR/com/twinproxypatchrenderer/StringDecrypt.java) 行解密表"

echo "==> 3/6 编 StringDecrypt"
$JDK/javac -proc:none -nowarn -encoding UTF-8 -cp "$CP" -d $OUT $RR/com/twinproxypatchrenderer/StringDecrypt.java

echo "==> 4/6 组 stage"
cp -r $OUT/. $STAGE/
cp $RR/fabric.mod.json $STAGE/fabric.mod.json
cp $RR/mixins.twinproxypatchrenderer.json $STAGE/mixins.twinproxypatchrenderer.json
cp -r $RR/assets $STAGE/assets

echo "==> 5/6 打包"
rm -f $JAR
$JDK/jar --create --file $JAR -C $STAGE .
echo "    $(stat -c%s $JAR) B / $(unzip -l $JAR | tail -1 | awk '{print $2}') 条目"

echo "==> 6/6 Hardener"
rm -rf .build/hardener_r && mkdir -p .build/hardener_r
$JDK/javac -nowarn -cp "$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar" -d .build/hardener_r $R/tools/BytecodeHardener.java
$JDK/java -cp ".build/hardener_r:$R/tools/asm-9.7.jar:$R/tools/asm-tree-9.7.jar" BytecodeHardener $JAR $JAR.hard.jar "com/twinproxypatchrenderer/TwinProxyPatchRenderer"
mv -f $JAR.hard.jar $JAR

echo "==> 完成: $(basename $JAR) $(stat -c%s $JAR) B / $(unzip -l $JAR | tail -1 | awk '{print $2}') 条目 / $(unzip -l $JAR | grep -c '\.class') class"
