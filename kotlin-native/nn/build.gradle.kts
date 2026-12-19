import java.util.Properties
import java.util.zip.ZipFile

plugins { base }

// Use the compiler shipped with the pinned release to build the local target classes.
// Nothing is installed over the distribution or the user's Gradle/Konan caches.
val nativeHome = providers.gradleProperty("konanHome")
    .orElse(providers.environmentVariable("KONAN_HOME"))
    .orElse(providers.provider { error("Set KONAN_HOME or -PkonanHome to a Kotlin/Native 2.5.0 distribution") })
val compiler = nativeHome.map { file("$it/konan/lib/kotlin-native-compiler-embeddable.jar") }
val sourcesZip = nativeHome.map { file("$it/sources/kotlin-stdlib-native-sources.zip") }
val overlay = layout.buildDirectory.file("tools/nn-compiler.jar")
val targets = file("../../native/utils/src/org/jetbrains/kotlin/konan/target")
val llvmAttributes = file("../backend.native/compiler/ir/backend.native/src/org/jetbrains/kotlin/backend/konan/llvm/LlvmAttributes.kt")
val compileTools = tasks.register<JavaExec>("compileTools") {
    val versionFile = file("${nativeHome.get()}/konan/konan.properties")
    inputs.file(versionFile)
    doFirst {
        val properties = Properties()
        versionFile.inputStream().use { properties.load(it) }
        check(properties.getProperty("compilerVersion") == "2.5.0") { "This bootstrap requires Kotlin/Native 2.5.0" }
    }
    inputs.files(targets, llvmAttributes, "tooling")
    outputs.file(overlay)
    classpath(files(compiler))
    mainClass = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
    jvmArgs("-XX:TieredStopAtLevel=1")
    args("-jdk-home", System.getProperty("java.home"), "-no-stdlib", "-no-reflect",
         "-classpath", compiler.get(), "-Xfriend-paths=${compiler.get()}",
         "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
         "-d", overlay.get().asFile, targets, llvmAttributes, file("tooling"))
}

fun JavaExec.tool(className: String) {
    dependsOn(compileTools)
    classpath(files(overlay, compiler))
    mainClass = className
    jvmArgs("-XX:TieredStopAtLevel=1", "-ea")
    systemProperty("konan.home", file(nativeHome.get()).absolutePath)
}

fun JavaExec.konanc() {
    tool("org.jetbrains.kotlin.cli.utilities.MainKt")
    args("konanc")
}

tasks.register<JavaExec>("listTargets") {
    konanc()
    args("-list-targets")
}

val unpackStdlib = tasks.register<Sync>("unpackStdlib") {
    from(sourcesZip.map { zipTree(it) })
    into(layout.buildDirectory.dir("stdlib-src"))
}

// Mirror runtime/build.gradle.kts source fragments. Recompile the shared IR with a
// real target manifest. Never relabel an existing platform library or copy Linux BC.
val stdlib = layout.buildDirectory.dir("stdlib")
val buildStdlib = tasks.register<JavaExec>("buildStdlib") {
    konanc()
    dependsOn(unpackStdlib)
    val src = layout.buildDirectory.dir("stdlib-src").get().asFile
    inputs.dir(src)
    outputs.dir(stdlib)
    maxHeapSize = "3g"
    args("-produce", "library", "-nopack", "-o", stdlib.get().asFile,
         "-module-name", "stdlib", "-no-default-libs", "-nostdlib", "-Xmulti-platform",
         "-Xallow-kotlin-package", "-Xexplicit-api=strict", "-Xexpect-actual-classes",
         "-Xstdlib-compilation", "-Xreturn-value-checker=full", "-Xcompanion-blocks",
         "-Xcollection-literals", "-Xcontext-sensitive-resolution", "-Xdont-warn-on-error-suppression",
         "-opt-in=kotlin.RequiresOptIn", "-opt-in=kotlin.contracts.ExperimentalContracts",
         "-opt-in=kotlin.ExperimentalMultiplatform", "-opt-in=kotlin.native.internal.InternalForKotlinNative",
         "-Xklib-relative-path-base=$src", "-Xmanifest-native-targets=nx,nn",
         "-Xfragment-refines=nativeMain:nativeWasm,nativeMain:nativeWasmWasi,nativeMain:common," +
                 "nativeWasmWasi:nativeWasm,nativeWasm:common,nativeWasm:commonNonJvm,commonNonJvm:common")
    // A response file also keeps the Windows command line short.
    workingDir(src)
    doFirst {
        val fragments = linkedMapOf(
            "common" to listOf("commonMain", "annotationsCommonMain", "assertionsCommonMain"),
            "commonNonJvm" to listOf("commonNonJvmMain"),
            "nativeWasm" to listOf("nativeWasmMain"),
            "nativeWasmWasi" to listOf("nativeWasmWasiMain"),
            "nativeMain" to listOf("nativeMain")
        )
        val files = fragments.flatMap { (fragment, dirs) ->
            dirs.flatMap { dir ->
                src.resolve(dir).walkTopDown().filter { it.extension == "kt" }
                    .map { fragment to it.relativeTo(src).invariantSeparatorsPath }.toList().sortedBy { it.second }
            }
        }
        val response = temporaryDir.resolve("sources.args")
        response.writeText(buildString {
            appendLine("-Xfragments=" + fragments.keys.joinToString(","))
            appendLine("-Xfragment-sources=" + files.joinToString(",") { (part, path) -> "$part:$path" })
            files.forEach { appendLine(it.second) }
        })
        args("@$response")
    }
}

for (target in listOf("nx", "nn")) {
    val dest = layout.buildDirectory.dir(target).get().asFile
    val klib = dest.resolve("game.klib")
    val sample = tasks.register<JavaExec>("${target}Klib") {
        group = "build"
        description = "Compile the sample game logic to a $target KLIB"
        konanc()
        dependsOn(buildStdlib)
        inputs.dir(stdlib)
        inputs.file("sample/Tick.kt")
        outputs.file(klib)
        args("-target", target, "-produce", "library", "-nostdlib", "-library", stdlib.get().asFile,
             "-o", klib, file("sample/Tick.kt"))
        doLast {
            ZipFile(klib).use { zip ->
                val metadata = Properties()
                zip.getInputStream(zip.getEntry("default/manifest")).use { metadata.load(it) }
                check(metadata.getProperty("native_targets") == target) { "Wrong KLIB target for $klib" }
            }
        }
    }
    tasks.check { dependsOn(sample) }

    tasks.register<JavaExec>("${target}RuntimeProbe") {
        group = "verification"
        description = "Compile and check the $target ABI using community nn::os declarations"
        tool("nn.RuntimeProbeKt")
        for (key in listOf("llvmHome", "nnSdk", "sysroot", "gnuHeaders", "executeOnly.$target", "targetTriple.$target", "osArchive.$target")) {
            providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
        }
        // Intentionally re-check external headers, tools and symbol lists on every invocation.
        args(target, layout.buildDirectory.dir("$target/native").get().asFile)
    }
}

// Standalone POSIX host checks. Mock declarations never enter a target compile.
tasks.register("hostTest") { group = "verification" }
for ((test, source) in mapOf("os_probe" to "probe/os_probe.cpp", "porting" to "../runtime/src/main/cpp/Porting.cpp")) {
    val exe = layout.buildDirectory.file("host/$test").get().asFile
    val compile = tasks.register<Exec>("compileHost_${test}") {
        outputs.file(exe)
        inputs.files(source, "probe", "../runtime/src/main/cpp")
        commandLine(providers.gradleProperty("hostCxx").getOrElse("clang++"), "-std=c++17",
                    "-pthread", "-O2", "-Wall", "-Wextra", "-Werror", "-DKONAN_NN=1",
                    "-Iprobe/tests/mock", "-Iprobe", "-I../runtime/src/main/cpp",
                    source, "probe/tests/${test}_test.cpp", "-o", exe)
    }
    val run = tasks.register<Exec>("testHost_${test}") {
        dependsOn(compile)
        timeout.set(java.time.Duration.ofSeconds(30))
        commandLine(exe)
    }
    tasks.named("hostTest") { dependsOn(run) }
}
