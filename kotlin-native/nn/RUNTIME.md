# Kotlin/nn 运行时接入

先按[项目说明](README.md)建立独立 Gradle 工程，再用 `nxRuntime`、`nnRuntime` 单独检查运行时，或直接执行 `nxStatic`、`nnStatic`。静态库任务会先构建相应的运行时。

## 运行时如何随项目生成

[RuntimeBuild.kt](tooling/RuntimeBuild.kt) 按 Kotlin 2.5.0 的[运行时模块划分](../runtime/build.gradle.kts)选择 104 个源文件。每个目标从源码生成 15 个 LLVM 位码模块，放在新工程的 `build/kotlinNn/<target>/runtime/`。其中 73 个文件编入 `runtime.bc`，包括线程注册、Worker、协作暂停、异常和内存管理。编译时排除单元测试和测试辅助代码。各模块由 LLVM 21 的 `llvm-link` 合并，K/N 在生成静态库时选择需要的模块。仓库没有为主机提供预编译的 Linux 运行时。

- `compiler_interface.bc` 向 K/N 提供头部对象、类型元数据和栈帧布局。静态库没有可执行入口，程序启动和最终链接由游戏负责。
- `custom_alloc.bc` 使用 K/N 自己的页分配器。两个目标均关闭 mmap。默认用 `calloc/free` 获取页，也可以接入宿主堆。
- `gc` 可以选择 `stwms`、`cms`、`pmcs` 或 `noop`，`gcSchedulerType` 可以选择 `manual`、`adaptive` 或 `aggressive`。默认 `stwms + manual`，游戏应在适当时机调用 `GC.collect()` 并测量停顿。手动调度仍然需要后台线程。仅在短时排错时选 `noop`，它不会回收对象。
- 其余模块支持异常、调试和编译器所需的占位接口。保留上游 `objc` 模块名，未启用 Objective-C 互操作。外部调用检查和平台崩溃处理器使用上游空实现。
- 修改 `gc` 或调度策略后可以复用同一目标的位码。修改 CPU、ABI、SDK、Clang 参数或宿主宏时，应重新生成对应目标的位码和静态库。不要混合两代平台的产物。

运行时默认使用 C++17 和异常展开。游戏的其他翻译单元可以使用 `-fno-exceptions -fno-rtti`。异常必须在 Kotlin 内部捕获，宿主回调同样不能向 Kotlin 抛出 C++ 异常。游戏和静态库需要兼容的 C++ ABI、线程模型、TLS 和展开器。

## 宿主接口

[KonanNnHost.h](../runtime/src/main/cpp/KonanNnHost.h) 提供两对可选的 C 函数。新工程构建后也能在 `build/kotlinNn/kit/runtime/src/main/cpp/` 找到这个头文件。宏必须用于编译运行时。两项可以单独启用，默认均关闭。

```kotlin
kotlinNn {
    nx {
        gc.set("stwms")
        gcSchedulerType.set("manual")
        clang {
            defines.put("KONAN_NN_HOST_GC_PAGES", "1")
            defines.put("KONAN_NN_HOST_LOG", "1")
        }
    }
}
```

| 宿主实现 | 约定 |
| --- | --- |
| `knn_host_alloc_gc_page(bytes)` | 返回至少按 `alignof(max_align_t)` 对齐的独占可写内存。运行时负责清零。空指针或对齐错误会触发致命错误。 |
| `knn_host_free_gc_page(page, bytes)` | 用匹配的堆释放页，收到原始指针与字节数。GC 可以缓存未使用的页。 |
| `knn_host_write(stream, utf8, bytes)` | 1 为普通输出，2 为错误输出。字节串可能含 NUL、没有结束符或只有半行。异步记录时要立即复制。 |
| `knn_host_flush()` | 刷新此前收到的输出。 |

四个函数可能在多条线程、初始化和故障处理期间调用。实现须线程安全，禁止回调 Kotlin 或抛异常。GC 页接口只覆盖 K/N 管理堆的页。C++ 容器、线程栈、TLS 记录、导出字符串及 `nativeHeap` 仍可能使用系统堆。示例代码见[宿主测试](probe/tests/runtime_hooks.cpp)。若要控制总体内存预算，请同时记录这些分配及 GC 峰值。

## 平台依赖与边界

| 部分 | 当前实现 | 仍需目标环境确认 |
| --- | --- | --- |
| 当前线程与退出 | [Porting.cpp](../runtime/src/main/cpp/Porting.cpp) 直接调用 `nn::os::GetCurrentThread`、`GetThreadId`、`AllocateTlsSlot`、`GetTlsValue`、`SetTlsValue`。每个运行时保留一个槽，线程退出按逆序执行回调。辅助线程命名用 `SetThreadName`。 | 线程结束时仍可访问该槽，回调与 C++ TLS 的销毁顺序正确。另有编译器生成的 TLS，不能仅凭槽测试判断兼容。静态库须驻留到相关线程全部退出。 |
| Worker 与 GC | [WorkerThread.hpp](../runtime/src/main/cpp/WorkerThread.hpp) 在 `KONAN_NN` 下使用 C++ 标准线程、互斥量、条件变量及单调计时。Worker 持有自己创建的线程句柄，外部线程只记录 ID。 | SDK 标准库的线程入口、栈预算、优先级、超时与休眠恢复。若 Worker 创建时标准库抛出线程资源错误，运行时会撤销注册并抛出 Kotlin IllegalStateException。其他后台线程与进程内存耗尽仍可能触发致命错误。不要让 Kotlin 栈帧跨真实线程迁移。 |
| 异常与诊断 | 使用 `_Unwind_Backtrace` 和 `_Unwind_GetIP` 获取地址。未读取 `/proc/self/exe`，不依赖 `dladdr` 或运行时符号表。 | 保留可读的展开表、类型与只读数据。按模块加载地址、构建标识和未剥离符号离线还原调用栈。在真实执行权限下验证展开、析构、GC 和回调。 |
| 输入输出、内存统计 | 默认输出至 C 标准流。`readLine()` 和 `readlnOrNull()` 返回空值，POSIX 文件描述符堆转储返回失败，进程峰值 RSS 返回 0 表示不可用。 | 若平台没有标准输出流，启用宿主日志。进程内存应使用宿主统计。 |
| 平台信息 | `Platform.cpuArchitecture` 为 ARM64。为兼容 2.5.0 的枚举，`Platform.osFamily` 仍为 `UNKNOWN`。可用处理器数来自 C++ 标准库，忽略环境变量覆盖。 | 平台特化代码放到 `src/nxMain/kotlin` 或 `src/nnMain/kotlin`。根据游戏可用核心和线程预算配置并发度。 |
| UUID 与原生互操作 | 随机 UUID 使用[公开声明](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/include/nn/crypto.h#L13-L14)的 `nn::crypto::GenerateCryptographicallyRandomBytes`。运行时构建需要相应头文件。原生对齐分配使用 `malloc`、`std::align` 和配对释放。 | 使用 UUID 时确认终链真的提供该符号并能处理失败。不要把 Kotlin 对齐分配的指针直接交给宿主 `free`。 |

[公开 OS 头文件](https://github.com/open-ead/nnsdk/blob/e585f731b08b3568bc0c773fccb8c113ccb970a6/include/nn/os.h)用于编译验证。两代使用相同社区声明属于原型假设。线程探针还会检查 `FreeTlsSlot`，真正的运行时保留进程级槽，并会用到探针未覆盖的符号。逐项核对最终 `static/imports.txt`，尤其是 C++ 标准库、线程、TLS、数学和展开依赖。

`gnuHeaders` 模式会经 libstdc++ 引入 GNU ABI、pthread 或 glibc 符号。它只用于 Linux 对照。换用目标 SDK 时，先切换到匹配的 `sysroot`、C/C++ 头、SDK 声明和编译参数，再重建完整静态库。先做[社区线程探针](community/README.md)，再做[宿主集成测试](integration/README.md)。两者仍需真实平台库、启动代码和打包流程才能在主机模拟器上运行。

## 回归宿主接口

在独立测试项目中保留库名 `game`，启用上面两项宏、`stwms + manual` 和 GNU 头模式。将 [runtime_hooks.kt](probe/tests/runtime_hooks.kt) 加入 `src/nxMain/kotlin`，执行 `./gradlew nxStatic`。本测试会分配 2 MiB 的数组，并在释放后显式收集。不要把测试入口加入正式游戏。

在 Linux 或 WSL 的本目录执行以下命令。需要 Linux AArch64 GNU 交叉工具链、QEMU user-mode 及同一份社区头文件。`game` 指向测试项目。

```bash
set -eu
game="$HOME/projects/my-game"
deps="${KONAN_DATA_DIR:-$HOME/.konan}/dependencies"
cxx="${GXX_ARM:-$deps/aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2/bin/aarch64-unknown-linux-gnu-g++}"
qemu="${QEMU_ARM:-$deps/qemu-aarch64-static-5.1.0-linux-2/qemu-aarch64}"
bin="$game/build/kotlinNn/nx/static"
out=$(mktemp -d)
"$cxx" -std=c++17 -O2 -fPIC -fno-exceptions -fno-rtti -funwind-tables \
    -DKNN_QEMU_OS -I"$NN_SDK/include" -I../runtime/src/main/cpp -I"$bin" \
    probe/tests/runtime_hooks.cpp integration/qemu_os.cpp "$bin/libgame.a" \
    -pthread -ldl -lm -Wl,--gc-sections -o "$out/hooks"
timeout 45 "$qemu" -cpu cortex-a57 -L "$("$cxx" -print-sysroot)" "$out/hooks"
```

成功时返回 0，输出中的 `result=0 logs=1` 表示 Kotlin 检查通过且宿主收到包含 NUL 的 UTF-8 输出。分配和释放计数都应大于零，具体值取决于分配器与进程状态。测试通过注入 UUID 服务失败，检查能否回到 Kotlin 并捕获异常。它还会检查 1 到 4096 字节的多种对齐、原生缓冲区清零、GC 分配与释放时的字节数。测试替身只链接进 Linux 测试程序。

## 模拟 Worker 线程配额耗尽

此测试单独使用默认工程的 [game.kt](integration/game.kt) 和 [worker.kt](integration/worker.kt)，关闭前述两个宏，移除 `runtime_hooks.kt`。将 [worker_failure.kt](probe/tests/worker_failure.kt) 加入 `src/commonMain/kotlin`，然后重新运行 `./gradlew nxStatic nnStatic`。沿用上一节的 Linux 变量和输出目录。

```bash
for target in nx nn; do
    cpu=cortex-a57
    if [ "$target" = nn ]; then cpu=max; fi
    bin="$game/build/kotlinNn/$target/static"
    "$cxx" -std=c++17 -O2 -fPIC -fno-exceptions -fno-rtti -funwind-tables \
        -static-libstdc++ -Wl,--gc-sections,--wrap=pthread_create \
        -DKNN_QEMU_OS -I"$NN_SDK/include" -I"$bin" \
        probe/tests/worker_failure.cpp integration/qemu_os.cpp "$bin/libgame.a" \
        -pthread -ldl -lm -o "$out/failure-$target"
    timeout 60 "$qemu" -cpu "$cpu" -L "$("$cxx" -print-sysroot)" "$out/failure-$target"
done
```

测试宿主通过 GNU 链接器使指定的 `pthread_create` 调用返回 `EAGAIN`。静态链接 libstdc++ 是为了拦截其内部的创建请求。每个目标分别检查 50 次异常、活动 Worker 数量、动态名称弱引用回收、重新创建和 100 次显式 GC。它只模拟 C++ 标准库报告的创建失败，不能覆盖主机资源耗尽时系统直接中止进程的情形。
