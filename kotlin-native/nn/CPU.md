# Switch 两代 CPU 与编译选项

| 目标 | 处理器 | Clang 与 LLVM 默认 CPU | 默认 execute-only |
| --- | --- | --- | --- |
| `nx` | Tegra X1 / X1+ 的 Cortex-A57 | `cortex-a57` | 关 |
| `nn` | Tegra T239 的 Cortex-A78C | `cortex-a78c` | 开 |

初代参考 [Switchbrew 的 Tegra X1 记录](https://switchbrew.org/wiki/Tegra_X1)与 [NVIDIA 对 X1 CPU 的说明](https://developer.nvidia.com/blog/nvidia-jetson-tx1-supercomputer-on-module-drives-next-wave-of-autonomous-machines/)。二代的 [Switchbrew T239 记录](https://switchbrew.org/wiki/Switch_2:_Tegra_T239)、[Digital Foundry 的规格分析（1 分 50 秒）](https://www.youtube.com/watch?v=huxDoYXS8Ng&t=110s)和 [Tom’s Hardware 的芯片分析](https://www.tomshardware.com/pc-components/cpus/nintendo-switch-2s-soc-die-shot-reveals-8x-a78c-cores-1-536-ampere-shaders-and-samsungs-8n-process)均指向 Cortex-A78C。

这足以选择 LLVM 处理器模型。二代的 `aarch64-unknown-none-elf` 仍是用于交叉编译实验的通用 triple。特定 SDK 的 triple、平台保留寄存器、TLS、返回地址签名、展开器和最终段权限都需要另行核对。不得用二代构建出的库替换初代库。

## 覆盖 CPU 与 ISA

默认值在 [konan.properties](../konan/konan.properties) 中。使用 [Gradle 模板](template/build.gradle.kts) 时，在应用的 `build.gradle.kts` 里按目标配置。以下是二代的示例。

```kotlin
kotlinNn {
    nn {
        clang {
            cpu.set("cortex-a78c")
            executeOnly.set(true)
            framePointers.set(true)
        }
    }
}
```

| Gradle DSL | K/N 属性 | 效果 |
| --- | --- | --- |
| `cpu.set("generic")` | `targetCpu.nn=generic` | 退回通用 AArch64。适合先排查旧模拟器或工具链不支持某些指令的问题。也应移除自行添加的高级 ISA 特性 |
| `features.addAll("+reserve-x18", "-lse")` | `targetCpuFeatures.nn=+reserve-x18,-lse` | 保留 X18，禁用 LSE 原子指令。只用于项目确有此要求或对照实验 |
| `executeOnly.set(false)` | `executeOnly.nn=false` | 关闭只执行代码生成。只在允许读取代码页的环境测试 |
| `framePointers.set(true)` | `framePointers.nn=true` | 为 Kotlin 与运行时的非叶函数保留帧指针，和 AArch64 Clang 的 `-fno-omit-frame-pointer` 一致 |

`targetCpu` 使用不带扩展后缀的处理器名。`targetCpuFeatures` 中的每个 LLVM 特性都要带 `+` 或 `-`，逗号分隔。工具拒绝重复特性、宿主 CPU 选择器 `native` 和通过特性重复指定 execute-only。特性名以实际 LLVM 版本为准，部分未知特性只产生警告。可用下列命令核对工具链。

```bash
clang --target=aarch64-unknown-none-elf --print-supported-cpus
llc -mtriple=aarch64-unknown-none-elf -mattr=help
```

[NintendoConfigurables](../../native/utils/src/org/jetbrains/kotlin/konan/target/Configurables.kt) 将配置同时传给 Clang 驱动的 `-mcpu`、Kotlin 生成函数的 `target-cpu` 与 `target-features` 属性，以及最终出码的 `clang -cc1 -target-cpu` 和 `-target-feature`。请避免在额外驱动选项中加入冲突的 `-march`、`-mcpu` 等参数。使用预编译位码时须核对它自己的函数属性，改变最终 cc1 选项无法保证覆盖已有属性。

## 怎样确认 CPU 确实影响出码

以下小实验只改变处理器模型，保持 triple 和优化级别相同。使用 K/N 2.5.0 配套的 Clang 21.1.6 复核过。

```bash
for cpu in cortex-a57 cortex-a78c generic; do
    echo "$cpu"
    echo 'int increment(int *p) { return __atomic_fetch_add(p, 1, __ATOMIC_ACQ_REL); }' |
        clang --target=aarch64-unknown-none-elf -mcpu="$cpu" -O2 -S -x c - -o -
done
```

在这个原子加法样例中，A78C 生成 `ldaddal`，A57 和 generic 生成 `ldaxr`、`stlxr` 与重试分支。对 A78C 增加 `-Xclang -target-feature -Xclang -lse` 也会产生重试循环。这个差异能验证编译配置是否生效。帧时间和性能收益仍要在真实工作负载上测量。

运行 [README 中的交叉探针](README.md) 后，在当前目录检查 `build/nn/native/clang.args`，再运行 `llvm-dis build/nn/native/Porting.bc -o -` 查看函数属性。默认应出现 `"target-cpu"="cortex-a78c"` 和包含 `+execute-only` 的特性列表。对照实验还需要检查最终静态库的所有可执行节及宿主模块的实际内存权限。
