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
            assertTrue(target in manager.enabledByHost.getValue(KonanTarget.MINGW_X64))
            assertTrue(target in manager.enabledByHost.getValue(KonanTarget.LINUX_X64))
            assertFalse(target in manager.enabledByHost.getValue(KonanTarget.MACOS_ARM64))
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
