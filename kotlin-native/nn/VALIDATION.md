# Kotlin/nn 2.5.0-nn.1 验证记录

2026-12-19 · 上游 Kotlin/Native 2.5.0 · Linux x86-64 · JDK 21 · Gradle 9.8.1 · K/N Clang 21.1.6 · LLVM 工具 21.1.8

## 从独立工程到 C++ 调用

复现命令与交叉工具链准备见[部署说明](README.md)。测试采用 [open-ead/nnsdk](https://github.com/open-ead/nnsdk/tree/e585f731b08b3568bc0c773fccb8c113ccb970a6) 的公开声明、GNU 8.3.0 交叉头、AArch64 Linux 链接器和 QEMU 用户态。两个静态库都从自己的目标 KLIB 和 15 个运行时位码模块构建。Linux 只在最终测试程序中提供测试用 OS 实现。

```bash
KNN_TEST_ROUNDS=100 bash kotlin-native/nn/integration/gradle-smoke.sh --offline
```

[脚本](integration/gradle-smoke.sh) 在带空格的临时路径创建项目。入口模块通过目标变体消费 `:logic`，调用其 `increment` 函数。检查生成的 C API 只导出入口的 `tick`，没有导出依赖的 `increment`。先用本地复合构建完成静态库与宿主运行，再移除 checkout 引用、清理输出，从刚发布的文件型 Maven 仓库重新构建双目标 KLIB 和探针。最后故意使用不一致版本，验证插件拒绝加载。

| 多模块测试 | nx | nn |
| --- | ---: | ---: |
| 静态库字节数 | 1,026,452 | 1,018,364 |
| 带 PURECODE 的非空执行节 / 总数 | 0 / 668 | 668 / 668 |
| 终链前外部符号数 | 79 | 79 |
| 新建宿主线程 / 实际 TLS 退出回调 | 200 / 200 | 200 / 200 |
| Kotlin → C → Kotlin 重入 | 4,000 | 4,000 |
| 实际抛出且在 Kotlin 捕获的异常 | 4,000 | 4,000 |
| 循环对象图 / 显式 GC | 100 / 200 | 100 / 200 |
| Kotlin Worker 启动与终止 | 100 | 100 |
| 检测到的错误 | 0 | 0 |

默认启用优化、STWMS 和手动调度。以上是这一组样本的测量值，源文件、构建路径、工具链、GC 以及导出集合都会影响字节数和符号数量。GNU 链接使用 `--wrap=__cxa_throw` 统计实际抛出。QEMU 分别选择 `cortex-a57` 与 `max`，不用于测量主机帧时间。

## 其他已验证的路径

- Gradle 可从本地发行包和文件型 Maven 镜像安装编译器。项目能在缺少 SDK 时列出任务并构建 KLIB。二次 `assemble` 可复用未变化的任务输出。构建不会覆盖非空游戏目录。
- 15 项选取的原生工具测试通过，含 CPU、LLVM 特性、执行权限开关、归档及按目标选择位码目录。C++ 宿主单测覆盖 TLS、创建线程和 Worker 同步。十个线程探针符号通过测试提供方的部分链接检查。
- 自定义 cc1 路径可含空格。A78C 与 A57 在原子加法样例中产生不同指令。更改 CPU 后复用旧运行时会被拒绝。失败的编译和部分发布不会留下可误用的新配置记录。
- 除默认策略外，`nx` 的 PMCS 加 adaptive、`nn` 的 CMS 加 adaptive 也各跑过 100 轮。noop 仅做编译测试。另用 Linux ARM64 libc++ 21、libc++abi 和 libunwind 跑过二代样本，682 个非空执行节全部带 PURECODE。
- [单独的失败注入](RUNTIME.md)在每个目标模拟 50 次线程创建失败，均由 Kotlin 捕获，清理名称引用并成功重试。初代另测宿主 GC 页、内嵌 NUL 的日志、原生分配对齐及 UUID 服务失败。测试用实现没有编入插件的目标运行时。

## 仍需真实平台验证的部分

1. 按已知可运行的目标程序核对 sysroot、C++ ABI、TLS 访问指令、平台保留寄存器、返回地址签名与异常展开。对照 `static/imports.txt` 逐项确认宿主可以提供的符号。GNU 验证模式仍会依赖 GNU libc 和 pthread。
2. 先用[独立探针](community/README.md)核对线程槽、退出回调与线程对象的真实行为，再将对应目标的库和 C API 加入宿主。此处没有可启动的 Horizon 程序或完整的 SDK 实现。
3. 检查终链模块的执行权限、可读常量区、展开信息、链接器跳板和初始化段。代码节标记不能证明 XOM 下能正确执行。随后在目标环境重复异常、Worker、GC、低内存和休眠恢复测试。
