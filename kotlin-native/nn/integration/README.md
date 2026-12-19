# 用 C++ 宿主验证 Kotlin 静态库

每个目标分别以 [game.kt](game.kt) 为入口源码，库名用 `game`。保留导出的 C API 头文件。启用 STWMS、手动 GC 调度和 `disableMmap`。若要检验 Kotlin 运行时内部创建的线程，再将 [worker.kt](worker.kt) 加入同一次 Kotlin 编译。

## 接入游戏

1. 用宿主构建系统包含对应目标生成的 `game_api.h`，链接同一构建的 `libgame.a`。保持 Kotlin 运行时所需的 C++ 库、异常和展开支持。宿主自身的 C++ 文件可以关闭异常和 RTTI。
2. 在线程系统可用后，从普通 OS 线程调用 `game_symbols()->kotlin.root.game.tick(41)`，应返回 `42`。最终链接、入口和进程生命周期归宿主管理。
3. [host.cpp](host.cpp) 给出了完整验证。将该文件加入独立测试程序，调用一次 `extern "C" int knn_test_game()`。返回值为零表示全部通过，1 表示首个 tick 结果异常，2 表示后续检查失败。带 Worker 验证时给该文件定义 `KNN_TEST_WORKER`。不要在游戏中定义 `KNN_QEMU_MAIN` 或 `KNN_QEMU_OS`，也不要编译 [qemu_os.cpp](qemu_os.cpp)。

回调仅在 `dispatch` 调用期间有效。Kotlin 收到负值时在库内抛出并捕获异常，正向路径同步回调宿主，再从宿主重入 `tick`。宿主回调不可向 Kotlin 抛出异常。本例的函数指针和 `void*` 互转依赖目标 ABI 支持。启动测试后保持静态库驻留。

## Linux 或 WSL2 回归测试

用 Linux x86-64 上 K/N 2.5.0 的 AArch64 GNU 交叉工具链及 QEMU user-mode 运行。首次构建官方 `linux_arm64` 对照时会准备交叉编译依赖。若缺少 QEMU，可将 `QEMU_ARM` 指向本机的 `qemu-aarch64`。也可用 `GXX_ARM` 指定带有相应 sysroot 的 AArch64 Linux g++。用 `newGame` 创建的项目已经包含两个 Kotlin 文件。配置好该项目的 SDK 和 LLVM 路径后，在 fork 的本目录 `kotlin-native/nn/integration` 运行以下命令。

```bash
export KONAN_HOME=/opt/kotlin-native-prebuilt-linux-x86_64-2.5.0
export NN_SDK="$HOME/src/nnsdk"
game="$HOME/projects/my-game"
(cd "$game" && ./gradlew nxStatic nnStatic)
export KNN_TEST_WORKER=1
bash run.sh linux_arm64
bash run.sh nx "$game/build/kotlinNn/nx/static"
bash run.sh nn "$game/build/kotlinNn/nn/static"
```

后两个目录各自包含 `libgame.a` 和 `game_api.h`。请使用 GNU 头文件模式生成的测试库，并让 `NN_SDK` 指向编译它时所用的 [社区头文件仓库](https://github.com/open-ead/nnsdk/tree/e585f731b08b3568bc0c773fccb8c113ccb970a6)。若只编译了 `game.kt`，请去掉 `KNN_TEST_WORKER=1`。脚本会从 fork 的样例源码重新编译 Linux 对照，两个主机目标则直接使用新项目产物。请在改动样例的导出名和行为之前运行。

脚本用 GNU 链接器的 `--wrap=__cxa_throw` 在测试程序中统计真正发生的抛出，随后转交原展开器。该计数仅适用于此样例。需要更多轮次时可以运行以下命令。

```bash
KNN_TEST_ROUNDS=100 KNN_TEST_WORKER=1 KNN_QEMU_TIMEOUT=90s bash run.sh nn "$game/build/kotlinNn/nn/static"
```

每轮由两个新宿主线程调用 Kotlin 后等待。主线程先收集堆并检查有强引用的循环对象，随后让两个线程并发调用，等待它们退出，再移除强引用并检查弱引用是否已清空。默认共检查 8 个宿主线程、160 次重入回调、160 次异常路径、4 个循环对象和 8 次显式 GC。成功时输出 `errors=0`。使用 `nx` 和 `nn` 时还逐轮核对了宿主线程退出时实际执行的 TLS 回调数。

`nx` 使用 QEMU 的 `cortex-a57`，`nn` 使用 `max` 以支持较新的指令。测试双只在最终 Linux 测试程序中提供线程 ID、命名接口和一个基于 pthread 的 TLS 槽。此处的二进制使用 GNU C++ ABI，QEMU 没有模拟 Horizon、Switch 2 的具体 CPU 或只执行页权限。真实 SDK 的 C++ ABI、线程退出顺序、展开器、最终段权限和打包运行仍需单独验证。
