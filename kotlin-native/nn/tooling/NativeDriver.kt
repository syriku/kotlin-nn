/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package nn

import org.jetbrains.kotlin.cli.bc.K2Native
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageRenderer
import org.jetbrains.kotlin.cli.common.messages.PrintingMessageCollector
import org.jetbrains.kotlin.config.Services
import org.jetbrains.kotlin.konan.exec.Command
import org.jetbrains.kotlin.konan.target.HostManager
import org.jetbrains.kotlin.konan.target.RelocationModeFlags
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Run the release backend with the fork's target definitions, stdlib and target-built runtime. */
fun main(args: Array<String>) {
    require(args.size >= 5) { "Expected target, runtime directory, stdlib, entry KLIB, output prefix and optional compiler args" }
    val (target, runtime, stdlib, entry, output) = args
    val prefix = File(output).absoluteFile
    require(prefix.name.matches(Regex("[a-zA-Z_][a-zA-Z_0-9]*"))) { "Use a C identifier for the library name" }
    val destination = Files.createDirectories(prefix.parentFile.toPath())
    val stage = Files.createTempDirectory(destination, "link-").toFile()
    try {
        val tools = ConsoleToolchain(target, stage)
        tools.compile(File(runtime).canonicalFile, File(stdlib).canonicalFile, File(entry).canonicalFile,
            stage.resolve(prefix.name), args.drop(5))
        tools.verifyArchive(prefix.name)
        for (file in stage.listFiles().orEmpty().filter { it.isFile }) {
            Files.move(file.toPath(), destination.resolve(file.name), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        stage.deleteRecursively()
    }
}

private fun ConsoleToolchain.compile(nativeDir: File, stdlib: File, entry: File, output: File, extra: List<String>) {
    val gc = option("gc.$name") ?: "stwms"
    val scheduler = option("gcSchedulerType.$name") ?: "manual"
    require(gc in setOf("stwms", "cms", "pmcs", "noop")) { "Unsupported gc.$name=$gc" }
    require(scheduler in setOf("manual", "adaptive", "aggressive")) { "Unsupported gcSchedulerType.$name=$scheduler" }
    require(nativeDir.resolve("runtime.bc").isFile && nativeDir.resolve("compiler_interface.bc").isFile) {
        "Missing $name runtime in $nativeDir"
    }
    val runtimeFlags = nativeDir.resolve("clang.args")
    require(runtimeFlags.isFile && runtimeFlags.readLines() == out.resolve("clang.args").readLines()) {
        "Runtime in $nativeDir was built with different Clang settings. Rebuild the $name runtime."
    }
    require(stdlib.resolve("default/manifest").isFile && entry.isFile) { "Expected stdlib $stdlib and entry KLIB $entry" }

    // Distinct arrays preserve Windows paths and avoid re-tokenizing commas in LLVM features.
    val compiler = K2Native()
    val parsed = compiler.createArguments()
    compiler.parseArguments(extra.toTypedArray(), parsed)
    require(parsed.freeArgs.isEmpty() && parsed.target == null && parsed.produce == null &&
        parsed.outputName == null && parsed.includes.isEmpty() && parsed.runtimeFile == null &&
        parsed.clangOptions.isEmpty() && parsed.overrideKonanProperties.isEmpty() && parsed.llvmVariant == null &&
        parsed.allocator == null && parsed.gc == null && !parsed.debug && !parsed.nostdlib) {
        "Extra arguments conflict with the console target, runtime, optimized static output or Gradle Clang settings"
    }
    val required = mapOf("gc" to gc, "gcSchedulerType" to scheduler, "disableMmap" to "true")
    val binary = parsed.binaryOptions.toList()
    for (arg in binary) {
        require(arg.substringBefore('=') !in required) { "Use the Gradle console settings instead of -Xbinary=$arg" }
    }
    parsed.binaryOptions = (binary + required.map { (key, value) -> "$key=$value" }).toTypedArray()
    parsed.target = name
    parsed.produce = "static"
    parsed.outputName = output.path
    parsed.optimization = true
    parsed.includes = arrayOf(entry.path)
    parsed.nostdlib = true
    parsed.libraries = (listOf(stdlib.path) + parsed.libraries.toList()).toTypedArray()

    val host = HostManager.host
    val executable = option("cc1Executable.$name")?.let {
        val file = File(it)
        require(file.isAbsolute && file.isFile) { "Expected an absolute path to a Clang executable, got $file" }
        properties.setProperty("cc1Executable.$name", file.invariantSeparatorsPath)
        file.path
    } ?: llvm.resolve("bin/clang++").path
    val overrides = properties.stringPropertyNames().filter {
        it.endsWith(".$name") || it == "targetToolchain.$host-$name" || it == "llvmHome.$host"
    }.sorted().map { "$it=${properties.getProperty(it)}" }
    parsed.overrideKonanProperties = (overrides + "nativeRuntimeDir.$name=${nativeDir.invariantSeparatorsPath}").toTypedArray()

    check(config.staticLibraryRelocationMode == RelocationModeFlags.Mode.PIC)
    val cc1 = config.clangFlags + listOf("-triple", triple) + config.clangOptFlags +
        options("cc1Args.$name") + listOf("-mrelocation-model", "pic")
    parsed.clangOptions = cc1.toTypedArray()
    output.parentFile.resolve("cc1.args").writeText((listOf(executable) + cc1).joinToString("\n", postfix = "\n"))
    println("Compiling ${entry.name} for $name with GC=$gc, scheduler=$scheduler, disableMmap=true")
    val messages = PrintingMessageCollector(System.err, MessageRenderer.PLAIN_FULL_PATHS, parsed.verbose)
    check(compiler.exec(messages, Services.EMPTY, parsed) == ExitCode.OK) { "Kotlin/Native failed for $name" }
}

// llvm-readelf -SW. Some Kotlin symbol names contain spaces, so anchor at the section type.
private val textSection = Regex("""^\s*\[\s*\d+]\s+.+?\s+\S+\s+\w+\s+\w+\s+([0-9a-fA-F]+)\s+\w+\s+(\w*X\w*)\s+\d+\s+\d+\s+\d+\s*$""")

private fun ConsoleToolchain.verifyArchive(base: String) {
    // Kotlin/Native adds the lib prefix only when it isn't already present.
    val archive = out.resolve("lib${base.removePrefix("lib")}.a")
    val header = out.resolve("${base}_api.h")
    check(archive.isFile && header.isFile) { "Missing archive or API header for $base" }
    val sections = Command("llvm-readelf", "-hSW", archive.path).getOutputLines()
    val machines = sections.filter { it.trimStart().startsWith("Machine:") }
    check(machines.isNotEmpty() && machines.all { "AArch64" in it }) { "Expected AArch64 ELF for $name" }
    val text = sections.mapNotNull { textSection.matchEntire(it) }.filter { it.groupValues[1].toLong(16) > 0 }
    val pure = text.count { 'y' in it.groupValues[2] }
    check(text.isNotEmpty() && pure == if (config.executeOnly) text.size else 0) {
        "AArch64 PURECODE on $pure/${text.size} nonempty executable sections, executeOnly=${config.executeOnly}"
    }
    fun symbols(mode: String) = Command("llvm-nm", "-g", mode, "-j", archive.path).getOutputLines()
        .filter { it.isNotBlank() && !it.endsWith(':') }.toSet()
    val defined = symbols("--defined-only")
    check("${base}_symbols" in defined) { "Missing C entry point for $base" }
    val imports = (symbols("-u") - defined).sorted()
    out.resolve("imports.txt").writeText(imports.joinToString("\n", postfix = "\n"))
    val forbidden = imports.filter {
        it.startsWith("Kotlin_") || it.startsWith("KotlinNative_") ||
            it in setOf("mmap", "munmap", "dladdr", "syscall", "gettid")
    }
    check(forbidden.isEmpty()) { "Unexpected runtime imports for $name: $forbidden" }
    println("$name ${archive.name}: ${archive.length()} bytes, PURECODE $pure/${text.size}, ${imports.size} external symbols")
}
