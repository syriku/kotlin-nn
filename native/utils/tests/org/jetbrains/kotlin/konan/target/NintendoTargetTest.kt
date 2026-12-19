/*
 * Copyright 2010-2026 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package org.jetbrains.kotlin.konan.target

import org.jetbrains.kotlin.konan.TempFiles
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Properties

class NintendoTargetTest {
    @Test
    fun targetsAreDistinctAndUseArm64Elf() {
        val manager = HostManager()
        for ((name, target) in mapOf("nx" to KonanTarget.NX, "nn" to KonanTarget.NN)) {
            assertEquals(target, manager.targetByName(name))
            assertEquals(name, target.presetName)
            assertEquals(Family.NN, target.family)
            assertEquals(Architecture.ARM64, target.architecture)
            assertEquals(BinaryFormat.ELF, target.binaryFormat())
            assertFalse(target.supportsLibBacktrace())
            assertTrue(target.supportsGccUnwind())
            assertTrue(target in manager.enabledByHost.getValue(KonanTarget.MINGW_X64))
            assertTrue(target in manager.enabledByHost.getValue(KonanTarget.LINUX_X64))
            assertFalse(target in manager.enabledByHost.getValue(KonanTarget.MACOS_ARM64))
        }
    }

    @Test
    fun runtimeDirectoryOverridesAreAbsoluteAndTargetSpecific(@TempDir root: Path) {
        val home = root.resolve("toolchain").toString()
        val targets = listOf(KonanTarget.NX, KonanTarget.NN)
        val overrides = targets.associate { "nativeRuntimeDir.$it" to root.resolve("runtime files/$it").toString() }
        val distribution = Distribution(home, propertyOverrides = overrides + ("nativeRuntimeDir.linux_arm64" to "ignored"))
        for (target in targets) {
            val directory = overrides.getValue("nativeRuntimeDir.$target")
            assertEquals(directory, distribution.defaultNatives(target))
            assertEquals("$directory/runtime.bc", distribution.runtime(target))
            assertEquals("$directory/compiler_interface.bc", distribution.compilerInterface(target))
            val invalid = Distribution(home, propertyOverrides = mapOf("nativeRuntimeDir.$target" to "relative/path"))
            assertThrows<IllegalArgumentException> { invalid.defaultNatives(target) }
            assertEquals("$home/konan/targets/$target/native", Distribution(home).defaultNatives(target))
        }
        assertEquals("$home/konan/targets/linux_arm64/native", distribution.defaultNatives(KonanTarget.LINUX_ARM64))
    }

    @Test
    fun cpuAndFeaturesAreConsistentAcrossDriverAttributesAndCc1() {
        val props = Properties().apply {
            setProperty("targetCpu.nx", "cortex-a57")
            setProperty("targetCpu.nn", "cortex-a78c")
            setProperty("targetCpuFeatures.nn", "+reserve-x18,-lse")
            setProperty("executeOnly.nn", "true")
        }
        fun config(target: KonanTarget) = loadConfigurables(target, props, null) as NintendoConfigurables
        val nx = config(KonanTarget.NX)
        assertEquals("cortex-a57", nx.targetCpu)
        assertEquals(listOf("-mcpu=cortex-a57"), nx.clangDriverFlags)
        assertEquals(listOf("-target-cpu", "cortex-a57"), nx.clangFlags)
        assertEquals(null, nx.targetCpuFeatures)

        val nn = config(KonanTarget.NN)
        assertEquals("cortex-a78c", nn.targetCpu)
        assertEquals("+reserve-x18,-lse,+execute-only", nn.targetCpuFeatures)
        assertEquals(
            listOf("-mcpu=cortex-a78c", "-Xclang", "-target-feature", "-Xclang", "+reserve-x18",
                   "-Xclang", "-target-feature", "-Xclang", "-lse", "-mexecute-only"),
            nn.clangDriverFlags
        )
        assertEquals(
            listOf("-target-cpu", "cortex-a78c", "-target-feature", "+reserve-x18",
                   "-target-feature", "-lse", "-target-feature", "+execute-only"),
            nn.clangFlags
        )

        props.setProperty("targetCpu.nn", "generic")
        props.remove("targetCpuFeatures.nn")
        props.setProperty("executeOnly.nn", "false")
        val generic = config(KonanTarget.NN)
        assertEquals(listOf("-mcpu=generic"), generic.clangDriverFlags)
        assertEquals(listOf("-target-cpu", "generic"), generic.clangFlags)
        assertEquals(null, generic.targetCpuFeatures)
    }

    @Test
    fun ambiguousCpuAndFeatureOptionsAreRejected() {
        fun config(name: String, value: String) = loadConfigurables(
            KonanTarget.NN, Properties().apply { setProperty("$name.nn", value) }, null
        ) as NintendoConfigurables
        for (cpu in listOf("native", "cortex-a78c+crc", "generic -march=armv8-a")) {
            assertThrows<IllegalArgumentException> { config("targetCpu", cpu).clangDriverFlags }
        }
        for (features in listOf("crc", "+lse,-lse", "+execute-only", "-execute-only", "+lse,")) {
            assertThrows<IllegalArgumentException> { config("targetCpuFeatures", features).clangFlags }
        }
    }

    @Test
    fun driverFlagsArePerTargetAndOnlyArchivesAreSupported(@TempDir root: Path) {
        val properties = Properties().apply {
            setProperty("dependenciesUrl", "https://example.invalid")
            setProperty("llvmHome.${HostManager.host}", root.toString())
            setProperty("libffiDir.${HostManager.host}", root.toString())
            setProperty("executeOnly.nn", "true")
        }
        for (target in listOf(KonanTarget.NX, KonanTarget.NN)) {
            properties.setProperty("targetTriple.$target", "aarch64-none-elf")
            properties.setProperty("targetToolchain.${HostManager.host}-$target", root.toString())
            properties.setProperty("targetSysRoot.$target", root.toString())
            val platform = Platform(loadConfigurables(target, properties, root.toString()))
            val flags = platform.configurables as NintendoConfigurables
            assertEquals(target == KonanTarget.NN, "+execute-only" in flags.clangFlags)
            assertEquals(target == KonanTarget.NN, "+execute-only" in flags.targetCpuFeatures.orEmpty().split(','))
            assertTrue("-fPIC" in platform.clang.clangArgs)
            assertEquals(target == KonanTarget.NN, "-mexecute-only" in platform.clang.clangXXArgs)
            assertFalse(platform.clang.clangArgs.any { it.startsWith("--gcc-toolchain=") })

            fun commands(kind: LinkerOutputKind) = with(platform.linker) {
                LinkerArguments(
                    TempFiles(root.toString()), listOf("tick.o"), "libtick.a",
                    emptyList(), emptyList(), emptyList(), optimize = false, debug = false, kind = kind, outputDsymBundle = ""
                ).finalLinkCommands()
            }

            val archive = commands(LinkerOutputKind.STATIC_LIBRARY).single()
            assertTrue(archive.argsWithExecutable.first().endsWith("/bin/llvm-ar"))
            assertTrue("libtick.a" in archive.args)
            assertThrows<IllegalArgumentException> { commands(LinkerOutputKind.DYNAMIC_LIBRARY) }
            assertThrows<IllegalArgumentException> { commands(LinkerOutputKind.EXECUTABLE) }
        }
    }
}
