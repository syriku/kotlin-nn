/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package nn

import org.jetbrains.kotlin.konan.exec.Command
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// Matches runtime/build.gradle.kts and RuntimeModule.kt. The compiler chooses one
// GC and one scheduler at link time. No launcher or platform symbol reader.
private val modules = linkedMapOf(
    "compiler_interface" to "compiler_interface",
    "runtime" to "main",
    "exceptionsSupport" to "exceptions_support",
    "objc" to "objc",
    "debug" to "debug",
    "custom_alloc" to "alloc/custom",
    "noop_externalCallsChecker" to "externalCallsChecker/noop",
    "noop_crashHandler" to "crashHandler/noop",
    "same_thread_ms_gc" to "gc/stms",
    "concurrent_ms_gc" to "gc/cms",
    "pmcs_gc" to "gc/pmcs",
    "noop_gc" to "gc/noop",
    "manual_gcScheduler" to "gcScheduler/manual",
    "adaptive_gcScheduler" to "gcScheduler/adaptive",
    "aggressive_gcScheduler" to "gcScheduler/aggressive"
)

private fun sources(root: File) = root.walkTopDown().filter {
    it.isFile && it.extension in setOf("cpp", "mm") &&
        !it.nameWithoutExtension.endsWith("Test") && !it.nameWithoutExtension.endsWith("TestSupport")
}.toList().sortedBy { it.invariantSeparatorsPath }.also {
    require(it.isNotEmpty()) { "Missing runtime sources in ${root.absolutePath}" }
}

/** Rebuild every selected runtime module for the actual console triple. */
fun main(args: Array<String>) {
    val (name, destination) = args
    val out = File(destination).canonicalFile
    // Keep the old fingerprint paired with the old modules until publication.
    Files.createDirectories(out.toPath())
    val stage = Files.createTempDirectory(out.toPath(), "rt-").toFile()
    try {
        val tools = ConsoleToolchain(name, stage)
        val link = option("llvmLink") ?: "llvm-link"
        val jobs = option("jobs")?.toInt() ?: minOf(4, Runtime.getRuntime().availableProcessors())
        require(jobs > 0) { "jobs must be positive" }
        require(tools.sdk.resolve("nn/crypto.h").isFile) { "Missing nn/crypto.h for UUID generation" }
        val version = Command(link, "--version").getOutputLines().joinToString("\n")
        require("LLVM version 21." in version) { "Kotlin 2.5.0 requires LLVM 21 for bitcode linking, got $version" }
        val root = tools.runtime.parentFile.parentFile
        val flags = tools.flags + listOf(
            "-DUSE_GCC_UNWIND=1", "-I$root/utfcpp/cpp", "-I$root/objcExport/cpp",
            "-c", "-emit-llvm"
        )
        val inputs = modules.mapValues { (_, directory) -> sources(root.resolve("$directory/cpp")) }

        val failed = AtomicBoolean(false)
        Executors.newFixedThreadPool(jobs).use { pool ->
            val tasks = inputs.mapValues { (module, files) ->
                files.mapIndexed { index, source ->
                    pool.submit<File> {
                        check(!failed.get()) { "Another runtime compilation failed" }
                        val bitcode = stage.resolve("$module-$index.bc")
                        try {
                            Command(listOf(tools.clang) + flags + listOf(source.path, "-o", bitcode.path)).execute()
                        } catch (e: Exception) {
                            failed.set(true)
                            throw IllegalStateException("Compiling $source for $name failed", e)
                        }
                        bitcode
                    }
                }
            }
            for ((module, parts) in tasks) {
                val bitcode = stage.resolve("$module.bc")
                Command(listOf(link, "-o", bitcode.path) + parts.map { it.get().path }).execute()
                println("$name $module.bc from ${parts.size} source files")
            }
        }
        // An interrupted publication must never leave a valid fingerprint
        // next to a mixture of old and new modules.
        val fingerprint = out.resolve("clang.args").toPath()
        Files.deleteIfExists(fingerprint)
        for (module in modules.keys) {
            val file = stage.resolve("$module.bc")
            Files.move(file.toPath(), out.resolve(file.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        Files.move(stage.resolve("clang.args").toPath(), fingerprint)
    } finally {
        stage.deleteRecursively()
    }
}
