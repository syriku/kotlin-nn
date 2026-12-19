/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package nn

import org.jetbrains.kotlin.konan.target.*
import java.io.File
import java.util.Properties

fun option(key: String) = System.getProperty(key)?.takeIf { it.isNotBlank() }
fun options(key: String): List<String> = generateSequence(0) { it + 1 }
    .map { System.getProperty("$key.$it") }.takeWhile { it != null }.filterNotNull().toList()
fun path(key: String) = File(requireNotNull(option(key)) { "Specify -P$key=<path>" }).canonicalFile

/** One configuration for the probe, the native runtime, and the final compiler invocation. */
class ConsoleToolchain(val name: String, val out: File) {
    val target = HostManager().targetByName(name)
    val llvm = path("llvmHome")
    val sdk = path("nnSdk").resolve("include")
    private val gcc = option("gnuHeaders")?.let { File(it).canonicalFile }
    val sysroot = gcc?.resolve("sysroot") ?: path("sysroot")
    val runtime = File("../runtime/src/main/cpp")
    val clang = option("clang") ?: llvm.resolve("bin/clang++").path

    init {
        require(target.family == Family.NN && HostManager().isEnabled(target))
        require(sdk.resolve("nn/os.h").isFile) { "Missing community header $sdk/nn/os.h" }
        require(gcc == null || option("sysroot") == null) { "Choose either gnuHeaders or sysroot" }
        require(sysroot.isDirectory) { "Missing sysroot $sysroot" }
        require(out.isDirectory || out.mkdirs()) { "Cannot create $out" }
    }

    val properties = Properties().apply {
        File("../konan/konan.properties").inputStream().use { load(it) }
        setProperty("llvmHome.${HostManager.host}", llvm.invariantSeparatorsPath)
        setProperty("targetSysRoot.$name", sysroot.invariantSeparatorsPath)
        for (key in listOf("executeOnly", "targetTriple", "targetCpu", "targetCpuFeatures", "framePointers")) {
            option("$key.$name")?.let { setProperty("$key.$name", it) }
        }
        val opt = getProperty("clangOptFlags.$name").split(' ').toMutableList()
        for ((key, flag) in mapOf("functionSections" to "-ffunction-sections", "dataSections" to "-fdata-sections")) {
            option("$key.$name")?.let {
                opt.remove(flag)
                if (it.toBooleanStrict()) opt.add(flag)
            }
        }
        setProperty("clangOptFlags.$name", opt.joinToString(" "))
    }
    val config = loadConfigurables(target, properties, out.absolutePath) as NintendoConfigurables
    val platform = Platform(config)
    val triple = config.targetTriple.toString()
    val flags = buildList {
        addAll(platform.clang.clangXXArgs)
        addAll(listOf("-std=c++17", "-O2", "-DKONAN_NN=1", "-DKONAN_ARM64=1", "-DELFSIZE=64",
                      "-fno-aligned-allocation", "-I$runtime", "-I$sdk"))
        if (gcc != null) {
            add("-D_GNU_SOURCE")
            val cxx = gcc.resolve("include/c++/8.3.0")
            for (dir in listOf(cxx, cxx.resolve("aarch64-unknown-linux-gnu"), sysroot.resolve("usr/include"))) {
                require(dir.isDirectory) { "Missing cross headers $dir" }
                addAll(listOf("-isystem", dir.path))
            }
        }
        addAll(options("clangArgs.$name"))
    }

    init {
        require(config.targetTriple.architecture == "aarch64")
        println("$name  $triple  cpu=${config.targetCpu}  executeOnly=${config.executeOnly}  headers=${if (gcc == null) "sysroot" else "GNU fixture"}")
        // Record one argument per line so paths with spaces remain unambiguous.
        out.resolve("clang.args").writeText((listOf(clang) + flags).joinToString("\n", postfix = "\n"))
    }
}
