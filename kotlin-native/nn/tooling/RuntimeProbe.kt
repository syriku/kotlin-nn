/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package nn

import org.jetbrains.kotlin.konan.TempFiles
import org.jetbrains.kotlin.konan.exec.Command
import org.jetbrains.kotlin.konan.target.*
import java.io.File
import java.util.Properties

private fun option(key: String) = System.getProperty(key)?.takeIf { it.isNotBlank() }
private fun path(key: String) = File(requireNotNull(option(key)) { "Specify -P$key=<path>" }).canonicalFile

/** Compile the first runtime translation units and exercise the actual Konan archive writer. */
fun main(args: Array<String>) {
    val (name, destination) = args
    val target = HostManager().targetByName(name)
    require(target.family == Family.NN && HostManager().isEnabled(target))
    val out = File(destination).apply { mkdirs() }
    val llvm = path("llvmHome")
    val sdk = path("nnSdk").resolve("include")
    require(sdk.resolve("nn/os.h").isFile) { "Missing community header $sdk/nn/os.h" }
    val gcc = option("gnuHeaders")?.let { File(it).canonicalFile }
    require(gcc == null || option("sysroot") == null) { "Choose either gnuHeaders or sysroot" }
    val sysroot = gcc?.resolve("sysroot") ?: path("sysroot")
    require(sysroot.isDirectory) { "Missing sysroot $sysroot" }
    val properties = Properties().apply {
        File("../konan/konan.properties").inputStream().use { load(it) }
        setProperty("llvmHome.${HostManager.host}", llvm.invariantSeparatorsPath)
        setProperty("targetSysRoot.$name", sysroot.invariantSeparatorsPath)
        for (key in listOf("executeOnly", "targetTriple")) {
            option("$key.$name")?.let { setProperty("$key.$name", it) }
        }
    }
    val config = loadConfigurables(target, properties, out.absolutePath) as NintendoConfigurables
    val platform = Platform(config)
    val clang = llvm.resolve("bin/clang++").path
    val runtime = File("../runtime/src/main/cpp")
    val flags = buildList {
        addAll(platform.clang.clangXXArgs)
        addAll(listOf("-std=c++17", "-O2", "-DKONAN_NN=1", "-DKONAN_ARM64=1", "-DELFSIZE=64",
                      "-fno-aligned-allocation", "-I$runtime", "-I$sdk"))
        if (gcc != null) {
            // Header-only ABI exercise with the 2.5.0 linux_arm64 cross package.
            // No Linux runtime, object files or libraries are linked.
            add("-D_GNU_SOURCE")
            val cxx = gcc.resolve("include/c++/8.3.0")
            for (dir in listOf(cxx, cxx.resolve("aarch64-unknown-linux-gnu"), sysroot.resolve("usr/include"))) {
                require(dir.isDirectory) { "Missing cross headers $dir" }
                addAll(listOf("-isystem", dir.path))
            }
        }
    }
    val triple = config.targetTriple.toString()
    require(config.targetTriple.architecture == "aarch64")
    println("$name  $triple  executeOnly=${config.executeOnly}  headers=${if (gcc == null) "sysroot" else "GNU fixture"}")

    fun build(source: String, stem: String, extra: List<String> = emptyList()): File {
        val bc = out.resolve("$stem.bc")
        val obj = out.resolve("$stem.o")
        Command(listOf(clang) + flags + extra + listOf("-c", "-emit-llvm", source, "-o", bc.path)).execute()
        check(config.staticLibraryRelocationMode == RelocationModeFlags.Mode.PIC)
        Command(listOf(clang) + config.clangFlags + listOf("-triple", triple) + config.clangOptFlags +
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
    val linked = out.resolve("os_link_check.o")
    if (linked.exists()) check(linked.delete())
    option("osArchive.$name")?.let {
        val provider = File(it).canonicalFile
        require(provider.isFile) { "Missing community library $provider" }
        Command(llvm.resolve("bin/ld.lld").path, "-r", "--whole-archive", archive.path,
                "--no-whole-archive", provider.path, "-o", linked.path).execute()
        val defined = Command("llvm-nm", "-g", "--defined-only", "-j", linked.path).getOutputLines()
        val missing = expected - defined.toSet()
        check(missing.isEmpty()) { "Community library does not define $missing" }
        println("Partial link resolved all six OS imports using $provider")
    }
}

// llvm-readelf 21 -SW: [index] name type address offset size entsize flags ...
private val section = Regex("""\[\s*\d+\]\s+\S+\s+\S+\s+\w+\s+\w+\s+([0-9a-fA-F]+)\s+\w+\s+(\w+)\s+.*""")
