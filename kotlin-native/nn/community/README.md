# 在 C++ 宿主验证线程和 TLS

先单独运行这个探针，便于把平台线程问题和 Kotlin 初始化问题分开。探针不需要 Kotlin 运行时，也不定义游戏入口。两代主机各自构建，分别验证。

## 可用的公开接口

| 公开项目 | 可用于这项测试的部分 | 仍需要宿主提供的部分 |
| --- | --- | --- |
| [open-ead/nnsdk](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/CMakeLists.txt#L13-L25) | `nnSdk` 是 CMake 的接口目标，[os.h](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/include/nn/os.h) 声明了探针使用的十个函数 | 实现这些函数的目标代码和匹配的 ABI |
| [nnsdk-rs](https://docs.rs/nnsdk/latest/src/nnsdk/nn/os.rs.html) 和 [libc-nnsdk](https://docs.rs/libc-nnsdk/latest/src/libc/lib.rs.html) | 前者可交叉核对线程函数的 C++ 符号名，后者可核对部分 pthread 接口 | 外部函数的实现 |
| [libnx](https://switchbrew.github.io/libnx/thread_8h.html) | 具有自己的 C 线程与 TLS API，如 `threadCreate` 和 `threadTlsAlloc` | 此探针直接依赖 `nn::os`。仅链接 libnx 无法满足这些符号 |
| [Skyline](https://github.com/skyline-dev/skyline) | 在已有游戏进程中工作的项目 | 独立启动的宿主和平台运行时 |

当前未从这些项目中找到能单独链接并启动该探针的开源 `nn::os` 实现。模拟器依然需要可启动的客体程序。这里使用社区声明验证编译和符号，遵循[上游说明的适用范围](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/README.md)。Switch 2 暂用初代声明做交叉编译试验。

## 检查目标库

在[构建说明](../README.md)的 `nxRuntimeProbe` 或 `nnRuntimeProbe` 命令上按需要追加下列参数。路径指向本机静态库，`nn` 目标用对应的 `.nn` 后缀。

| 参数 | 检查范围 |
| --- | --- |
| `-PosArchive.nx=/path/to/provider.a` | [六项基础导入](../probe/os_probe.imports)。宿主负责启动和等待线程 |
| `-PthreadArchive.nx=/path/to/provider.a` | 同一库需要提供上述六项及[创建、启动、等待和销毁线程](thread_runner.imports)四项 |

任务以 `ld.lld -r` 部分链接后检查导入对应的定义。该检查允许其他未定义符号，也无法保证实现行为、栈约束、线程对象布局和 TLS 退出顺序。只提供动态导入的宿主可直接进行最终链接和运行测试。

## 运行探针

将生成的 `thread_runner.o` 和 `libknn_os_probe.a` 按此顺序加入宿主链接，在平台初始化后调用下列函数。把本目录加入头文件搜索路径，保留相邻的 `probe/` 目录。

```cpp
#include "thread_runner.h"

int testThreadExit(nn::os::ThreadType& unusedThread, void* stack,
                   std::size_t bytes, std::int32_t priority) {
    return knn_probe_nn_thread(&unusedThread, stack, bytes, priority);
}
```

宿主按目标平台约定提供可创建新线程的独占对象、独立工作栈、对齐方式、栈大小和优先级。请勿复用调用线程的栈。工作线程正常返回后，函数等待线程退出、销毁线程，再检查 TLS 退出回调。创建失败时跳过启动、等待和销毁。宿主在调用返回后回收存储。[社区头中的线程对象布局](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/include/nn/os/os_ThreadTypes.h) 随版本变化，探针只传递指针，不自行分配或读取线程对象字段。

如果引擎已有线程管理器，可以仅链接 `libknn_os_probe.a`，调用 [knn_probe_thread_tls_with_context](../probe/os_probe.h) 传入引擎上下文。回调需要启动一条全新 OS 线程，在其上执行一次入口并等待完整退出，成功返回 0。不要使用线程池。旧版 `knn_probe_thread_tls` 仍可用。

返回 0 表示通过。其他值是位掩码。

| 位值 | 检查失败 |
| --- | --- |
| 1 | 启动参数、创建线程或宿主回调失败 |
| 2 | 线程对象无效或工作线程 ID 与调用线程相同 |
| 4 | TLS 槽分配失败 |
| 8 | 线程间 TLS 隔离失败 |
| 16 | 工作线程写入的 TLS 值未能读回 |
| 32 | 工作线程未恰好触发一次析构回调，或调用线程提前触发析构 |

## Linux 对照

开发机的 `hostTest` 用 [std::thread 测试替身](../probe/tests/os_probe_test.cpp) 验证调用顺序、创建失败及 TLS 错误分支。也可在交叉编译后复用同一组测试。以下命令从 `kotlin-native/nn` 执行，`CROSS` 指向 AArch64 GNU g++，`QEMU` 指向 qemu-aarch64，`SYS` 是该交叉编译器的 Linux sysroot，`SDK` 是公开头文件仓库根目录。

```bash
set -eu
out=$(mktemp -d)
"$CROSS" -std=c++17 -O2 -pthread -fno-exceptions -fno-rtti -I"$SDK/include" -Iprobe \
    -c probe/tests/os_probe_test.cpp -o "$out/tests.o"
for target in nx nn; do
    dir="build/$target/native"
    "$CROSS" -pthread "$out/tests.o" "$dir/thread_runner.o" "$dir/libknn_os_probe.a" -o "$out/$target"
    timeout 20 "$QEMU" -cpu max -L "$SYS" "$out/$target"
done
```

这项对照仅验证 AArch64 机器码与 Linux 测试实现的协作。不要把测试实现加入游戏或平台库。模拟器与主机验收仍需使用各自的真实平台实现。
