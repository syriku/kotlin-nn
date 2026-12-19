# Kotlin/nn · 游戏逻辑工程

本工程把 Kotlin 编译到 AArch64 静态库，C++ 负责最终链接、进程入口和打包。先在 Linux x86-64 或 WSL2 验证。Windows 原生、Nintendo SDK、主机模拟器与硬件尚未实测。没有随包分发 SDK。

## 先检查 Kotlin

使用 JDK 21。若已有 fork，可以在 fork 根目录执行 `./gradlew -p kotlin-native/nn installKonan`。也可直接解压官方 Kotlin/Native 2.5.0 [Linux 包](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.5.0/kotlin-native-prebuilt-2.5.0-linux-x86_64.tar.gz) 或 [Windows 包](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.5.0/kotlin-native-prebuilt-2.5.0-windows-x86_64.zip)，设置 `KONAN_HOME` 为解压后含 bin、konan 和 sources 的目录。

在本工程根目录运行 `./gradlew check`（Windows 使用 `.\gradlew.bat check`）。首次运行会准备 Gradle 9.8.1 和可能缺少的 K/N 依赖。遇到权限错误可先运行 `chmod +x gradlew`。成功后可以改动 [game.kt](src/commonMain/kotlin/game.kt)，用 `nxKlib` 或 `nnKlib` 快速检查单个目标。另有独立的 `src/nxMain/kotlin` 和 `src/nnMain/kotlin` 目录约定。

`newGame` 生成的工程默认在 `nn.local.properties` 指向本机 fork。若工程根目录附带 `repo/`，说明拿到的是预构建的插件包，`nnRepository=repo` 指向它，不需要 clone Kotlin。要改用其他本地源码，请在 `nn.local.properties` 里用 `kotlinNnCheckout=D:/src/knn` 替换这一行。不要将本机路径、SDK 和私有仓库凭据提交到项目。

## 生成静态库

Linux 公开头文件示例需要完整 LLVM 21 命令行工具及 Git。先设置 `KONAN_HOME`，只需要执行一次克隆和工具链准备。使用 `installKonan` 时默认目录见首行。

```bash
export KONAN_HOME="${KONAN_HOME:-${GRADLE_USER_HOME:-$HOME/.gradle}/kotlin-nn/kotlin-native-prebuilt-linux-x86_64-2.5.0}"
export NN_SDK="$HOME/src/nnsdk"
git clone https://github.com/open-ead/nnsdk.git "$NN_SDK"
git -C "$NN_SDK" checkout --detach e585f731b08b3568bc0c773fccb8c113ccb970a6
"$KONAN_HOME/bin/kotlinc-native" src/commonMain/kotlin/game.kt -target linux_arm64 -produce static -o /tmp/knn_control
deps="${KONAN_DATA_DIR:-$HOME/.konan}/dependencies"
export KNN_LLVM_HOME="$deps/llvm-21-x86_64-linux-essentials-116"
export KNN_GNU_HEADERS="$deps/aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2/aarch64-unknown-linux-gnu"
export PATH="/usr/lib/llvm-21/bin:$PATH"
unset KNN_SYSROOT
./gradlew nxStatic nnStatic
```

`build/kotlinNn/<nx 或 nn>/static` 下的 `libgame.a`、`game_api.h` 是宿主输入。先查看 `imports.txt`、`clang.args` 和 `cc1.args`。上面的配置只适合 Linux AArch64 的验证宿主。切换到目标环境时撤销 `KNN_GNU_HEADERS`，在 [build.gradle.kts](build.gradle.kts) 里填写匹配的 `sdk`、`sysroot`、Clang 和 ABI 参数后重新构建。

[host.cpp](host/host.cpp) 提供验证入口 `knn_test_game()`。实际游戏应按需移除 Worker、GC 和回调测试，并将业务实现放入普通 KLIB 依赖以控制 C 导出。默认使用手动 GC 调度，需要宿主安排回收。详细用法请看 [fork 的部署与验证文档](https://github.com/syriku/kotlin-nn/tree/nn/2.5.0/kotlin-native/nn)。
