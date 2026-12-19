# Kotlin/nn · Gradle 到 AArch64 静态库

用独立的 Gradle 插件 `io.github.syriku.kotlin-nn`（版本 `2.5.0-nn.1`）创建游戏逻辑工程。插件基于官方 Kotlin/Native 2.5.0 加载本分支的编译器改动，重建双目标标准库，按游戏配置从源码构建运行时。游戏侧得到 C 头文件和静态库，无需 JVM 或 JIT。目标的启动、最终链接和打包属于 C++ 宿主。

| Gradle 任务 | 平台 | 默认 CPU | 默认 triple | execute-only |
| --- | --- | --- | --- | --- |
| `nxStatic` | Switch | `cortex-a57` | `aarch64-nintendo-nx-elf` | 关 |
| `nnStatic` | Switch 2 | `cortex-a78c` | `aarch64-unknown-none-elf` | 开 |

**实测范围为 Linux x86-64 编译、Linux AArch64 用户态 QEMU 运行。** 两个目标均由各自的 K/N 后端生成原生库。公开资料足以选择 CPU 模型。二代 triple 和复用初代公开 SDK 声明仍是实验假设。GNU 头模式会引入 GNU C++、libc 和线程符号，不能直接交给 Nintendo 环境链接。尚未验证 Windows 原生构建、主机模拟器、开发机、真实 SDK ABI 和最终 XOM 权限。详见 [验证记录](VALIDATION.md)、[CPU 依据](CPU.md)、[运行时](RUNTIME.md)、[宿主测试](integration/README.md)及[社区线程接口](community/README.md)。

## 1. 取得分支

Windows 主机建议先在 WSL2 跑完整验证。已有本地 clone 时，在包含本次改动的 `nn/2.5.0` 工作树里从第 2 步开始。需要保留现有分支或本地修改时可以用独立工作树。

```powershell
git -C D:/src/kotlin-nn fetch origin nn/2.5.0
git -C D:/src/kotlin-nn worktree add --detach D:/src/knn FETCH_HEAD
```

从远端 fork 开始时只取独立构建涉及的子目录。以下命令也适用于 Bash，按本机调整路径。

```powershell
git clone --depth=1 --filter=blob:none --single-branch --sparse --branch nn/2.5.0 https://github.com/syriku/kotlin-nn.git knn
cd knn
git sparse-checkout set gradle/wrapper kotlin-native/nn kotlin-native/konan kotlin-native/runtime/src kotlin-native/backend.native/compiler/ir/backend.native/src/org/jetbrains/kotlin/backend/konan/llvm native/utils/src/org/jetbrains/kotlin/konan/target
git rev-parse HEAD
```

默认锥形稀疏检出会保留上层文件，包括仓库根目录的 wrapper 和 `BitcodeCompiler.kt`。团队构建记录并固定已验证的提交 SHA。Git 地址只用于取源码，Gradle 直接消费本地复合构建或 Maven 制品。

## 2. 安装编译器，创建独立项目

需要 x86-64、完整 JDK 21 和仓库 wrapper（Gradle 9.8.1）。在 fork 根目录执行。首次联网下载 [Kotlin/Native 2.5.0](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.5.0/) 约 210 MiB。已经设置 `KONAN_HOME` 指向带 `sources` 的 2.5.0 解压目录时可以跳过安装。

```powershell
.\gradlew.bat -p kotlin-native/nn installKonan
.\gradlew.bat -p kotlin-native/nn newGame -PgameDir=D:/games/Bookshop
cd D:/games/Bookshop
.\gradlew.bat check
```

Linux / WSL2 下的等价命令如下。后续示例沿用这几个变量。

```bash
fork="$PWD"
game="$HOME/games/Bookshop"
./gradlew -p kotlin-native/nn installKonan
./gradlew -p kotlin-native/nn newGame "-PgameDir=$game"
cd "$game"
./gradlew check
```

- `installKonan` 写入 Gradle 用户目录下的 `kotlin-nn/kotlin-native-prebuilt-<host>-2.5.0`。内网可以传 `-PkonanRepository=https://.../maven2`，或直接传 `-PkonanArchive=D:/cache/kotlin-native-prebuilt-2.5.0-windows-x86_64.zip`。Linux 使用对应的 `.tar.gz`。只需安装一次，和后续构建分开执行。
- `newGame` 拒绝覆盖非空目录。传绝对路径，空格路径请给整个 `-P...` 参数加引号。生成独立 wrapper、Gradle Kotlin DSL、普通 Kotlin 文件及 C++ 验证宿主。项目的 `nn.local.properties` 只保留本机 checkout 路径，已加入忽略列表。
- `check` 编译两个 KLIB，不需要目标 SDK。第一次引用 checkout 会先编译本分支的工具、从源码重建 stdlib。首次编译可能需要 K/N 的宿主依赖。安装包和基础编译器不被修改。
- 可用 `-PkonanHome=...` 覆盖环境或默认安装路径。使用源码复合构建时，需让插件构建和游戏都能找到基础编译器，优先使用 `installKonan`、环境变量或命令行参数。只在游戏 DSL 内设置 `konanHome` 时，插件本身仍须先完成构建。

## 3. 不需要专有 SDK 的交叉编译

以下为 **Linux / WSL2 验证环境**。准备 Git、Bash、LLVM 21 工具和 QEMU user-mode。首次运行官方 linux_arm64 对照编译用于准备 K/N 的配套 Clang、libffi 和 AArch64 GNU 头文件。对照库不进入两代目标产物。按本机安装路径设置 `PATH`，确保能执行 `llvm-link`、`llvm-nm`、`llvm-readelf` 和 `llvm-dis`。K/N 的 essentials 压缩包通常不包含这四个工具。

```bash
export KONAN_HOME="${KONAN_HOME:-${GRADLE_USER_HOME:-$HOME/.gradle}/kotlin-nn/kotlin-native-prebuilt-linux-x86_64-2.5.0}"
export NN_SDK="$HOME/src/nnsdk"
git clone https://github.com/open-ead/nnsdk.git "$NN_SDK"
git -C "$NN_SDK" checkout --detach e585f731b08b3568bc0c773fccb8c113ccb970a6
export PATH="/usr/lib/llvm-21/bin:$PATH"
"$KONAN_HOME/bin/kotlinc-native" "$fork/kotlin-native/nn/sample/Tick.kt" -target linux_arm64 -produce static -o /tmp/knn_linux_control
deps="${KONAN_DATA_DIR:-$HOME/.konan}/dependencies"
export KNN_LLVM_HOME="$deps/llvm-21-x86_64-linux-essentials-116"
export KNN_GNU_HEADERS="$deps/aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2/aarch64-unknown-linux-gnu"
unset KNN_SYSROOT
cd "$game"
./gradlew nxRuntimeProbe nnRuntimeProbe
./gradlew nxStatic nnStatic
```

`assemble` 同时生成两代库。只开发初代时运行 `nxStatic` 即可。需要切换为目标 C/C++ 头时取消 `KNN_GNU_HEADERS`，改用 `KNN_SYSROOT`、`NN_SDK` 和对应目标的 Clang 设置，然后重新构建。切换大版本或改库名后建议 `clean`。

| 配置 | 环境变量 | Gradle 属性 | 作用 |
| --- | --- | --- | --- |
| `konanHome` | `KONAN_HOME` | `konanHome` | 基础编译器解压目录 |
| `llvmHome` | `KNN_LLVM_HOME` | `llvmHome` | K/N 配套 LLVM 根目录，含 bin/clang++、llvm-ar 和 libclang |
| `llvmTools` | `KNN_LLVM_TOOLS` | `llvmTools` | 可选，含 llvm-link、llvm-nm、llvm-dis、llvm-readelf 的工具目录。优先于 PATH |
| `sdk` | `NN_SDK` | `nnSdk` | 社区声明根目录，含 include/nn/os.h 与 include/nn/crypto.h |
| `sysroot` | `KNN_SYSROOT` | `sysroot` | 对应目标的 C/C++ 系统头和交叉 sysroot |
| `gnuHeaders` | `KNN_GNU_HEADERS` | `gnuHeaders` | Linux 验证用 GNU 8.3 头文件根目录，与 sysroot 二选一 |

可将属性写在用户的 `~/.gradle/gradle.properties` 或通过 `-P` 传递。Windows 属性文件中路径使用正斜杠。新项目的 `nn.local.properties` 只由生成项目的 settings 脚本读取插件来源，SDK 键应放在上表所列位置。避免提交 SDK、口令与本机绝对路径。

## 4. 游戏构建脚本

下面是[生成的 build.gradle.kts](template/build.gradle.kts) 的可选配置示例。SDK 路径由开发机注入。按目标设置的值覆盖公共约定。若两个目标使用不同的头文件来源，不要在全局同时设置 sysroot 和 gnuHeaders，可分别放进 `nx` 与 `nn`。

```kotlin
plugins { id("io.github.syriku.kotlin-nn") }

kotlinNn {
    baseName.set("game")
    jobs.set(4)
    nx {
        clang {
            cpu.set("cortex-a57")
            executeOnly.set(false)
        }
    }
    nn {
        gc.set("stwms")
        gcSchedulerType.set("manual")
        clang {
            cpu.set("cortex-a78c")
            executeOnly.set(true)
            framePointers.set(true)
            strictAliasing.set(false)
            cxxStandard.set("c++17")
            optimization.set("2")
            functionSections.set(true)
            dataSections.set(true)
            includeDirs.from(file("host/include"))
            defines.put("GAME_BUILD", "1")
            extraArgs.add("-Wno-unused-parameter")
        }
    }
}
```

| DSL | 传给哪里 |
| --- | --- |
| `clang.triple`、`cpu`、`features`、`executeOnly`、`framePointers` | 同一目标的运行时、Kotlin 后端和最终 Clang 出码。特性使用 `features.addAll("+reserve-x18", "-lse")` 等 LLVM 写法，按已确认的平台约定选用 |
| `cxxStandard`、`optimization`、`strictAliasing`、`msExtensions`、`includeDirs`、`systemIncludeDirs`、`defines`、`extraArgs` | 运行时 C++ 和探针的 Clang 驱动。优化值为 `"2"` 等，不带 `-O`。K/N 静态库固定启用 `-opt` |
| `functionSections`、`dataSections`、`cc1Args` | 分节选项同时传给 C++ 和最终出码。后者只传给 cc1，每项是单个参数，不能放驱动级参数 |
| `executable`、`cc1Executable` | 分别指定编译 C++ 位码和将 K/N 位码生成为机器码的 Clang 文件。默认均用配套 LLVM。替换时需兼容 LLVM 21 位码、目标属性及 cc1 参数。自定义驱动不会替换 K/N 内部 LLVM |
| `llvmLink`、`jobs` | 在 `kotlinNn` 层设置 `llvm-link` 可执行文件以及单目标并行编译数 |
| `compilerArgs`、`linkArgs` | 在各目标中设置 KLIB 编译与最终 K/N 静态库编译参数。可用 `linkArgs.add("-Xbinary=smallBinary=true")`。这些参数不负责游戏终链 |
| `gc`、`gcSchedulerType` | `stwms`、`cms`、`pmcs`、`noop` 以及 `manual`、`adaptive`、`aggressive`。默认 STWMS 加手动调度，需宿主安排 GC。noop 仅用于短时诊断 |

PIC 固定开启。Kotlin 运行时依赖异常和展开支持。游戏自己的 C++ 文件可单独禁用异常或 RTTI。请勿向运行时透传宿主的整套参数。堆页、日志接管和运行时限制见 [RUNTIME.md](RUNTIME.md)。每个目标的 `static/clang.args`、`static/cc1.args`、`static/imports.txt` 可用于核查配置和未解析符号。上游 Kotlin Gradle 插件不认识这里的自定义目标。当前提供的是本分支的独立插件，尚无完整 KMP、cinterop 生成、IDE 目标模型和自动平台库。

## 5. Kotlin 依赖和导出控制

公共源码放在 `src/commonMain/kotlin`，平台源码分别放在 `src/nxMain/kotlin`、`src/nnMain/kotlin`。每个目标把公共和平台目录合并为一次编译。它们是目录约定，没有建立完整的 KMP expect/actual 层级。可在目标块中用 `sources.from(file("more"))` 增加源码。

推荐把业务逻辑放在独立模块，只在入口模块导出需要给 C++ 调用的函数。先在游戏的 `settings.gradle.kts` 末尾加入 `include(":logic")`。在 `logic/build.gradle.kts` 中设置不同的库名。

```kotlin
plugins { id("io.github.syriku.kotlin-nn") }
kotlinNn { baseName.set("logic") }
```

将业务实现放进 `logic/src/commonMain/kotlin`。在游戏的 `build.gradle.kts` 加入以下依赖。使用 `./gradlew :nxStatic :nnStatic` 只构建根模块的静态库和所需的 KLIB。

```kotlin
dependencies {
    add("nxKlibs", project(":logic"))
    add("nnKlibs", project(":logic"))
}
```

也可在目标块中用 `libraries.from(files("libs/nx/logic.klib"))`，或在项目的 Maven 仓库配置好后使用 `add("nxKlibs", "com.example:logic-nx:1.0@klib")`。消费的是对应目标的原生 KLIB，不能直接使用 JVM JAR 或 linux_arm64 库。最终只把入口 KLIB 交给 `-Xinclude`，常规依赖通过 `-library` 提供。两个阶段都跟踪依赖文件。

## 6. 从源码依赖切到 Maven

生成工程的 `gradle.properties` 用 `kotlinNnVersion=2.5.0-nn.1` 固定版本。默认由 `nn.local.properties` 的 `kotlinNnCheckout` 指向本地 fork，通过 `includeBuild` 使用本地修改。也可以通过 `-PkotlinNnCheckout` 或环境变量 `KOTLIN_NN_CHECKOUT` 重新定位。版本不一致时构建会报错。

可以将插件及其 marker 发布到本地 Maven 目录。包含编译器补丁、重建的标准库、运行时源码及许可证，SDK、模拟实现和预编译目标代码不随插件分发。

```bash
"$fork/gradlew" -p "$fork/kotlin-native/nn" publish "-PnnPublishDir=$HOME/knn-repo"
cd "$game"
./gradlew "-PnnRepository=$HOME/knn-repo" nxStatic
```

去掉 `-PnnPublishDir` 时，默认写入 fork 的 `kotlin-native/nn/build/repo`。将完整目录按 Maven 布局放到团队仓库后，项目在 `nn.local.properties` 设置 `nnRepository=https://.../maven` 即可脱离 checkout。也支持 `KOTLIN_NN_REPOSITORY` 和 `-PnnRepository`，仓库优先于 checkout。私有仓库可在用户 Gradle 属性中设置 `kotlinNnUsername` 和 `kotlinNnPassword`。不同发布应递增插件版本并更新游戏的版本锁。这里没有向公共插件门户或 Maven Central 发布本分支。

## 7. C++ 宿主与回归

产物位于游戏工程的 `build/kotlinNn/nx/static/` 和 `build/kotlinNn/nn/static/`。将同一目标的 `game_api.h` 和 `libgame.a` 加入宿主。在引擎完成初始化后调用。

```cpp
#include "game_api.h"

int test_game() {
    return game_symbols()->kotlin.root.game.tick(41) == 42 ? 0 : 1;
}
```

完整测试入口见生成的 `host/host.cpp`。C++ 负责启动和停止线程、链接目标标准库、展开器以及 SDK。游戏进程中集成一个带运行时的最终 Kotlin 静态库。不要直接把多套带独立 K/N 运行时的静态库同时链接进同一进程。

在第 3 步的 Linux 环境执行。若 K/N 依赖里没有 QEMU，导出 `QEMU_ARM=/usr/bin/qemu-aarch64`。测试替身只链接进 Linux 测试进程。

```bash
cd "$fork"
./gradlew -p kotlin-native/nn hostTest check
export KNN_TEST_WORKER=1 KNN_TEST_ROUNDS=100
bash kotlin-native/nn/integration/run.sh nx "$game/build/kotlinNn/nx/static"
bash kotlin-native/nn/integration/run.sh nn "$game/build/kotlinNn/nn/static"
bash kotlin-native/nn/integration/gradle-smoke.sh
```

最后一条命令在临时目录中检查生成工程、复合构建、两代 KLIB 依赖、静态库、QEMU、Maven 消费和错误版本拒绝。可向脚本传 `--offline` 复用已就绪的工具链。只跑最初的 ABI 探针时，仍可在 fork 上用 `./gradlew -p kotlin-native/nn nxRuntimeProbe nnRuntimeProbe "-PllvmHome=$KNN_LLVM_HOME" "-PgnuHeaders=$KNN_GNU_HEADERS" "-PnnSdk=$NN_SDK"`。该命令使用 fork 的 `build/<target>/native/`。新工程的同名任务使用游戏的 `build/kotlinNn/<target>/probe/`。

[open-ead/nnsdk](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/CMakeLists.txt#L13-L25) 提供头文件接口。已有实现时可对探针添加 `-PthreadArchive.nx=...` 检查十个直接符号。启动真实客体还需要匹配的系统库、TLS、异常展开、可运行宿主和打包流程。XOM 验收需在终链后核对代码段权限、可读展开表及实际执行。此阶段只检查了静态库的代码节标记。
