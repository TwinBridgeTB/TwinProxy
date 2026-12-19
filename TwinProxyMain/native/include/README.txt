这几个头文件不是我的，是 JDK 自带的。

jni.h / jni_md.h / jvmti.h 取自 OpenJDK 发行版的 include 目录，版权归 Oracle 和 OpenJDK 贡献者，许可为 GPLv2 + Classpath Exception。放在这里只是为了让编译不用额外配 JDK 的 include 路径，内容没动，唯一改过的是两处 #include 写成相对路径（"include/jni_md.h"、"include/jni.h"），否则在这套目录结构里找不到。

不想带进门也行：删掉这三个文件，把源码里的 #include "include/jni.h" 改成 #include <jni.h>，然后在 CMakeLists 的 target_include_directories 里加上 ${JAVA_HOME}/include 和 ${JAVA_HOME}/include/win32。

MIT 的 LICENSE 不覆盖这三个文件。
