/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package nn

import org.jetbrains.kotlin.konan.TempFiles
import org.jetbrains.kotlin.konan.exec.Command
import org.jetbrains.kotlin.konan.target.*
import java.io.File

/** Compile the first runtime translation units and exercise the actual Konan archive writer. */
fun main(args: Array<String>) {
    val (name, destination) = args
    with(ConsoleToolchain(name, File(destination))) {
        probe()
    }
}

private fun ConsoleToolchain.probe() {
    fun build(source: String, stem: String, extra: List<String> = emptyList()): File {
        val bc = out.resolve("$stem.bc")
        val obj = out.resolve("$stem.o")
        Command(listOf(clang) + flags + extra + listOf("-c", "-emit-llvm", source, "-o", bc.path)).execute()
        check(config.staticLibraryRelocationMode == RelocationModeFlags.Mode.PIC)
        Command(listOf(option("cc1Executable.$name") ?: llvm.resolve("bin/clang++").path) + config.clangFlags + listOf("-triple", triple) + config.clangOptFlags + options("cc1Args.$name") +
                listOf("-mrelocation-model", "pic", bc.path, "-o", obj.path)).execute()
        val sections = Command("llvm-readelf", "-SW", obj.path).getOutputLines()
        val text = sections.mapNotNull { section.matchEntire(it.trim()) }
            .filter { it.groupValues[1].toLong(16) > 0 && 'X' in it.groupValues[2] }
        check(text.isNotEmpty() && text.all { ('y' in it.groupValues[2]) == config.executeOnly }) {
            "$stem has missing or inconsistent AArch64 PURECODE flags"
        }
        return obj
    }

    build("../runtime/src/compiler_interface/cpp/CompilerCInterface.cpp", "compiler_interface")
    val ir = Command("llvm-dis", out.resolve("compiler_interface.bc").path, "-o", "-").getOutputLines()
    check("target triple = \"$triple\"" in ir && ir.any { it.startsWith("target datalayout = ") }) {
        "Expected $triple and a data layout, got ${ir.filter { it.startsWith("target ") }}"
    }
    for (type in listOf("ObjHeader", "ArrayHeader", "TypeInfo", "FrameOverlay")) {
        check(ir.any { it.startsWith("%struct.$type = type ") }) { "Missing $type" }
    }
    val porting = build("$runtime/Porting.cpp", "Porting")
    val probe = build("probe/os_probe.cpp", "os_probe", listOf("-fno-exceptions", "-fno-rtti"))
    val expected = File("probe/os_probe.imports").readLines().sorted()
    fun imports(file: File) = Command("llvm-nm", "-u", "-j", file.path).getOutputLines()
        .filter { it.isNotBlank() && !it.endsWith(':') }.sorted()
    val runner = build("community/thread_runner.cpp", "thread_runner", listOf("-fno-exceptions", "-fno-rtti"))
    val threading = File("community/thread_runner.imports").readLines()
    check(imports(runner) == (threading + "knn_probe_thread_tls_with_context").sorted()) {
        "Unexpected thread runner imports: ${imports(runner)}"
    }
    val portImports = imports(porting)
    check(portImports.none { "pthread" in it || it == "syscall" })
    check(portImports.filter { it.startsWith("_ZN2nn") } == expected.filterNot { "FreeTlsSlot" in it }) {
        "Unexpected Porting.cpp imports: $portImports"
    }
    val archive = out.resolve("libknn_os_probe.a")
    if (archive.exists()) check(archive.delete())
    val temp = TempFiles()
    try {
        with(platform.linker) {
            LinkerArguments(temp, listOf(probe.path), archive.path, emptyList(), emptyList(), emptyList(),
                optimize = true, debug = false, kind = LinkerOutputKind.STATIC_LIBRARY, outputDsymBundle = "")
                .finalLinkCommands().forEach { it.execute() }
        }
    } finally {
        temp.dispose()
    }
    val actual = imports(archive)
    check(actual == expected) { "Unexpected OS probe imports: $actual" }
    println("Verified compiler interface, Porting.cpp and ${actual.size} direct nn::os imports in $archive")
    // Optional link check for a community implementation. Partial linking permits
    // unrelated host dependencies, so verify the six definitions explicitly.
    for ((key, objects) in mapOf("os" to emptyList(), "thread" to listOf(runner.path))) {
        val linked = out.resolve("${key}_link_check.o")
        if (linked.exists()) check(linked.delete())
        val provider = option("${key}Archive.$name")?.let { File(it).canonicalFile } ?: continue
        require(provider.isFile) { "Missing community library $provider" }
        Command(listOf(llvm.resolve("bin/ld.lld").path, "-r") + objects +
                listOf("--whole-archive", archive.path, "--no-whole-archive", provider.path, "-o", linked.path)).execute()
        val defined = Command("llvm-nm", "-g", "--defined-only", "-j", linked.path).getOutputLines()
        val requested = if (objects.isEmpty()) expected else expected + threading
        val missing = requested - defined.toSet()
        check(missing.isEmpty()) { "Community library does not define $missing" }
        println("Partial link resolved all ${requested.size} OS imports using $provider")
    }
}

// llvm-readelf 21 -SW: [index] name type address offset size entsize flags ...
private val section = Regex("""\[\s*\d+\]\s+\S+\s+\S+\s+\w+\s+\w+\s+([0-9a-fA-F]+)\s+\w+\s+(\w+)\s+.*""")
