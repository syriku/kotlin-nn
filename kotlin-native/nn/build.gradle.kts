import java.time.Duration
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    `java-gradle-plugin`
    `maven-publish`
}

group = "io.github.syriku"
version = "2.5.0-nn.1"
gradlePlugin {
    plugins.create("kotlinNn") {
        id = "io.github.syriku.kotlin-nn"
        implementationClass = "io.github.syriku.knn.ConsolePlugin"
    }
}
publishing {
    repositories.maven {
        name = "kit"
        url = uri(providers.gradleProperty("nnPublishDir").getOrElse(layout.buildDirectory.dir("repo").get().asFile.path))
    }
}

// This isolated build does not resolve the Kotlin Gradle plugin from Maven Central.
val windows = System.getProperty("os.name").startsWith("Windows")
val platformId = if (windows) "windows-x86_64" else "linux-x86_64"
val archiveKind = if (windows) "zip" else "tar.gz"
val installation = gradle.gradleUserHomeDir.resolve("kotlin-nn/kotlin-native-prebuilt-$platformId-2.5.0")
repositories {
    maven {
        url = uri(providers.gradleProperty("konanRepository").getOrElse("https://repo.maven.apache.org/maven2"))
        content { includeModule("org.jetbrains.kotlin", "kotlin-native-prebuilt") }
        metadataSources { artifact() }
    }
}
val release = configurations.create("konanRelease") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(release.name, "org.jetbrains.kotlin:kotlin-native-prebuilt:2.5.0:$platformId@$archiveKind")

tasks.register<Copy>("installKonan") {
    group = "build setup"
    description = "Install the upstream compiler in Gradle user home (or pass -PkonanArchive=...)"
    val archive = providers.gradleProperty("konanArchive").map { file(it) }.orElse(providers.provider { release.singleFile })
    from(archive.map { if (windows) zipTree(it) else tarTree(resources.gzip(it)) }) {
        eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
        includeEmptyDirs = false
    }
    into(installation)
    doLast {
        check(installation.resolve("konan/lib/kotlin-native-compiler-embeddable.jar").isFile)
        check(installation.resolve("sources/kotlin-stdlib-native-sources.zip").isFile)
        println("Kotlin/Native 2.5.0 installed at $installation")
    }
}

val nativeHome = providers.gradleProperty("konanHome")
    .orElse(providers.environmentVariable("KONAN_HOME"))
    .orElse(installation.absolutePath)
val compiler = nativeHome.map { file("$it/konan/lib/kotlin-native-compiler-embeddable.jar") }
val sourcesZip = nativeHome.map { file("$it/sources/kotlin-stdlib-native-sources.zip") }
val overlay = layout.buildDirectory.file("tools/nn-compiler.jar")
val targets = file("../../native/utils/src/org/jetbrains/kotlin/konan/target")
val llvmAttributes = file("../backend.native/compiler/ir/backend.native/src/org/jetbrains/kotlin/backend/konan/llvm/LlvmAttributes.kt")
val bitcodeCompiler = llvmAttributes.parentFile.parentFile.resolve("BitcodeCompiler.kt")
val compileTools = tasks.register<JavaExec>("compileTools") {
    val versionFile = file("${nativeHome.get()}/konan/konan.properties")
    inputs.file(versionFile)
    doFirst {
        val properties = Properties()
        versionFile.inputStream().use { properties.load(it) }
        check(properties.getProperty("compilerVersion") == "2.5.0") { "This bootstrap requires Kotlin/Native 2.5.0" }
    }
    inputs.files(targets, llvmAttributes, bitcodeCompiler, "tooling")
    outputs.file(overlay)
    classpath(files(compiler))
    mainClass = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
    jvmArgs("-XX:TieredStopAtLevel=1")
    args("-jdk-home", System.getProperty("java.home"), "-no-stdlib", "-no-reflect",
         "-classpath", compiler.get(), "-Xfriend-paths=${compiler.get()}",
         "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
         "-d", overlay.get().asFile, targets, llvmAttributes, bitcodeCompiler, file("tooling"))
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
        for (key in listOf("llvmHome", "nnSdk", "sysroot", "gnuHeaders", "executeOnly.$target",
                           "targetTriple.$target", "targetCpu.$target", "targetCpuFeatures.$target",
                           "osArchive.$target", "threadArchive.$target", "clang", "cc1Executable.$target")) {
            providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
        }
        // Intentionally re-check external headers, tools and symbol lists on every invocation.
        args(target, layout.buildDirectory.dir("$target/native").get().asFile)
    }
}

// Standalone POSIX host checks. Mock declarations never enter a target compile.
tasks.register("hostTest") { group = "verification" }
for ((test, source) in mapOf(
    "os_probe" to listOf("probe/os_probe.cpp", "community/thread_runner.cpp"),
    "porting" to listOf("../runtime/src/main/cpp/Porting.cpp"),
    "worker_thread" to emptyList()
)) {
    val exe = layout.buildDirectory.file("host/$test").get().asFile
    val compile = tasks.register<Exec>("compileHost_${test}") {
        outputs.file(exe)
        inputs.files(source, "probe", "community", "../runtime/src/main/cpp")
        commandLine(providers.gradleProperty("hostCxx").getOrElse("clang++"), "-std=c++17",
                    "-pthread", "-O2", "-Wall", "-Wextra", "-Werror", "-DKONAN_NN=1",
                    "-Iprobe/tests/mock", "-Iprobe", "-I../runtime/src/main/cpp",
                    *source.toTypedArray(), "probe/tests/${test}_test.cpp", "-o", exe)
    }
    val run = tasks.register<Exec>("testHost_${test}") {
        dependsOn(compile)
        timeout.set(Duration.ofSeconds(30))
        commandLine(exe)
    }
    tasks.named("hostTest") { dependsOn(run) }
}

// Ship only fork code, the rebuilt target stdlib and license notices. SDK headers,
// toolchains, mocks and platform-specific object files stay on the build machine.
val kit = tasks.register<Zip>("consoleKit") {
    dependsOn(compileTools, buildStdlib)
    archiveFileName.set("console-kit.zip")
    destinationDirectory.set(layout.buildDirectory.dir("kit"))
    from(overlay) { into("tools") }
    from(stdlib) { into("stdlib") }
    from("../konan/konan.properties") { into("konan") }
    from("../runtime/src") {
        into("runtime/src")
        include("**/cpp/**")
        exclude("**/*Test.*", "**/*TestSupport.*", "test_support/**")
    }
    from("probe") { into("nn/probe"); exclude("tests/**") }
    from("community") { into("nn/community") }
    from(nativeHome.map { file("$it/licenses") }) { into("licenses") }
}

tasks.processResources {
    from(kit)
    inputs.property("kitVersion", project.version.toString())
    val kitVersion = project.version.toString()
    doLast { destinationDir.resolve("kotlin-nn-version.txt").writeText(kitVersion) }
}

tasks.register("newGame") {
    group = "build setup"
    description = "Create an independent Gradle project at -PgameDir=<new directory>"
    val destination = providers.gradleProperty("gameDir").map { file(it).canonicalFile }
    val checkout = file("../..").canonicalFile
    val kitVersion = project.version.toString()
    val templateDir = file("template")
    val game = files("integration/game.kt", "integration/worker.kt")
    val host = file("integration/host.cpp")
    val fs = objects.newInstance<CopyService>()
    doLast {
        val dir = destination.orNull ?: error("Set -PgameDir=<absolute path to a new project>")
        check(!dir.exists() || dir.list()?.isEmpty() == true) { "Refusing to overwrite $dir" }
        fs.operations.copy {
            into(dir)
            from(templateDir) { exclude(".gitignore") }
            from(game) { into("src/commonMain/kotlin") }
            from(host) { into("host") }
            from(checkout) { include("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.*") }
        }
        // Gradle excludes .gitignore by default when walking a file tree.
        templateDir.resolve(".gitignore").copyTo(dir.resolve(".gitignore"))
        dir.resolve("gradlew").setExecutable(true)
        dir.resolve("gradle.properties").writeText("kotlinNnVersion=$kitVersion\n")
        dir.resolve("nn.local.properties").outputStream().use {
            Properties().apply { setProperty("kotlinNnCheckout", checkout.path) }.store(it, "Local checkout")
        }
        println("Created $dir with Kotlin/nn $kitVersion")
    }
}

interface CopyService {
    @get:javax.inject.Inject val operations: FileSystemOperations
}
