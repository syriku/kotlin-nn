# Kotlin/nn 开发基线

这是一套可以独立执行的 Gradle 构建。当前可验证两个编译目标、Kotlin 标准库和示例 KLIB、运行时的首批位码，以及直接引用社区头文件所声明的 `nn::os` 符号的静态库。全部输出都在本目录的 `build/` 下。示例 `tick` 尚未生成可供游戏调用的原生代码。

| 目标 | 对应平台 | 初始 triple | execute-only 默认值 |
| --- | --- | --- | --- |
| `nx` | Switch | `aarch64-nintendo-nx-elf` | 关闭 |
| `nn` | Switch 2 | `aarch64-unknown-none-elf` | 开启 |

两个目标均使用 ARM64、ELF 和 PIC。`nn` 暂用通用 ARM64 及与 `nx` 相同的公开头文件做结构性验证。其 CPU、平台寄存器、TLS 和调用约定尚待独立验证。即使两边的样本都能运行，也不能据此判定 ABI 兼容。

## 编译 Kotlin 样例

在仓库根目录运行。准备 JDK 21 和本机构建平台对应的 [Kotlin/Native 2.5.0 预编译包](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.5.0/)，保留其中的 `sources`。Gradle 使用仓库 wrapper，以下示例里的路径按本机安装位置调整。

```powershell
$env:KONAN_HOME = 'D:\toolchains\kotlin-native-prebuilt-windows-x86_64-2.5.0'
.\gradlew.bat -p kotlin-native/nn listTargets check
```

Linux 或 WSL2 下使用 Linux x86-64 发行包。

```bash
export KONAN_HOME="$HOME/toolchains/kotlin-native-prebuilt-linux-x86_64-2.5.0"
./gradlew -p kotlin-native/nn listTargets check
```

也可用 `-PkonanHome` 指定目录。首次运行 wrapper 需要下载 Gradle。验证基线为 Linux x86-64、JDK 21、Gradle 9.8.1，Windows 路径尚未实测。

1. `compileTools` 使用发行包的 JVM 编译器构建仓库中的目标定义、LLVM 属性和验证工具，将其放在此次编译进程的 classpath 首位。发行包文件保持原样。
2. `buildStdlib` 按 Kotlin 2.5.0 的源码集关系从附带源码编译标准库，清单包含 `nx` 和 `nn`。没有复制 Linux 运行时位码。
3. `nxKlib` 和 `nnKlib` 各自编译 [Tick.kt](sample/Tick.kt)，并验证 `build/<target>/game.klib` 中的 `native_targets`。只改示例时可以单独运行其中一个任务。

仓库内的 KGP 源码已生成 `nx {}`、`nn {}` 和源码集访问器。这里的独立构建先解决引导编译器看不到新目标的问题。官方 KGP、根构建使用的已发布 bootstrap 工具和现有 K/N 安装不会自动获得这些目标。完整发行版仍须集成同版 build-tools、KGP 和运行时。

## 运行时与社区接口

`hostTest` 在 POSIX 开发机上编译并执行两套测试。默认使用 `clang++`，可由 `-PhostCxx` 覆盖。这个任务只使用测试目录下的模拟实现，覆盖线程 ID、零号 TLS 槽、并发首次注册、逆序退出回调，以及分配失败、错误 ID、丢失的 TLS 值和缺失回调。

```bash
./gradlew -p kotlin-native/nn hostTest
```

交叉编译使用 [open-ead/nnsdk 的公开声明](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/include/nn/os.h)，无需专有 SDK。用 LLVM 21 的 `clang++` 和 `llvm-ar`，将同版本的 `llvm-dis`、`llvm-readelf`、`llvm-nm` 放进 PATH。下面的 Linux 命令采用 K/N 2.5.0 的 linux_arm64 交叉工具链作为 C/C++ 头文件来源。可通过在同一台机器上构建一次官方 linux_arm64 库准备这些依赖。

```bash
"$KONAN_HOME/bin/kotlinc-native" kotlin-native/nn/sample/Tick.kt -target linux_arm64 -produce static -o /tmp/knn_linux_control
deps="${KONAN_DATA_DIR:-$HOME/.konan}/dependencies"
llvm="$deps/llvm-21-x86_64-linux-essentials-116"
gcc="$deps/aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2/aarch64-unknown-linux-gnu"
sdk="$HOME/src/nnsdk"
git clone https://github.com/open-ead/nnsdk.git "$sdk"
git -C "$sdk" checkout --detach e585f731b08b3568bc0c773fccb8c113ccb970a6
export PATH="/usr/lib/llvm-21/bin:$PATH"
opts=(-p kotlin-native/nn "-PllvmHome=$llvm" "-PnnSdk=$sdk" "-PgnuHeaders=$gcc")
./gradlew "${opts[@]}" nxRuntimeProbe nnRuntimeProbe
./gradlew "${opts[@]}" nxRuntimeProbe nnRuntimeProbe -PexecuteOnly.nx=true -PexecuteOnly.nn=false
```

- `-PgnuHeaders` 仅用于公开头文件下的预验证。也可以改用 `-Psysroot` 指向自带 C/C++ 标准头的交叉 sysroot。两项互斥。
- `-PtargetTriple.nx` 与 `-PtargetTriple.nn` 可分别覆盖 triple，使用 Clang 规范化后的四段式名称。默认配置在 [konan.properties](../konan/konan.properties)。
- `-PexecuteOnly.nx` 与 `-PexecuteOnly.nn` 只接受 `true` 或 `false`。每次运行覆盖对应目标的产物。检查对象中所有非空可执行节的 PURECODE 标记。最终模块的段权限、展开信息和实际执行仍需单独验证。

每个目标在 `build/<target>/native/` 生成以下文件。

| 文件 | 验证内容 |
| --- | --- |
| `compiler_interface.bc` | 由实际 CompilerCInterface.cpp 构建。校验 triple、DataLayout 存在性及四个核心类型 |
| `Porting.bc`、`Porting.o` | 由运行时 Porting.cpp 构建。检查五个直接 OS 导入，排除 pthread 和 syscall 引用 |
| `libknn_os_probe.a` | 使用新目标的归档器生成。仅含线程探针，入口见 [os_probe.h](probe/os_probe.h)，未定义符号须与 [导入清单](probe/os_probe.imports) 一致 |

## 到模拟器的剩余工作

公开项目的 [nnSdk 是头文件接口](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/CMakeLists.txt#L13-L25)。要检查一个实际提供这些符号的社区静态库，可在上述命令中增加 `-PosArchive.nx=/absolute/path/to/provider.a` 或 `-PosArchive.nn=...`。任务使用 `ld.lld -r` 和 `llvm-nm` 验证六个符号均已定义。此步骤允许宿主的其他外部依赖，测试用模拟实现不能用于最终验收。

模拟器宿主应使用 [os_probe.h](probe/os_probe.h) 调用 `knn_probe_thread_tls`，传入一个在全新 OS 线程执行回调并等待线程退出的函数。返回零表示探针通过。启动、最终链接和打包由宿主承担。之后还需要完成 Worker、同步原语、分配器、异常展开和 GC 等模块，才能验证 Kotlin 导出的静态库。
