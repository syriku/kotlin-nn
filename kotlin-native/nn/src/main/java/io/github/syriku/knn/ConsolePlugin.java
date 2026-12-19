/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package io.github.syriku.knn;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.attributes.Attribute;
import org.gradle.api.file.*;
import org.gradle.api.provider.*;
import org.gradle.api.tasks.*;
import org.gradle.api.plugins.BasePlugin;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

import static io.github.syriku.knn.ConsoleExtension.*;

public class ConsolePlugin implements Plugin<Project> {
    private static final Attribute<String> TARGET = Attribute.of("io.github.syriku.kotlin-nn.target", String.class);

    private static String version() {
        try (var input = ConsolePlugin.class.getResourceAsStream("/kotlin-nn-version.txt")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private static void directory(Project project, DirectoryProperty property, String key, String env) {
        var providers = project.getProviders();
        property.convention(project.getLayout().dir(providers.gradleProperty(key)
                .orElse(providers.environmentVariable(env)).map(project::file)));
    }

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(BasePlugin.class);
        String actual = version();
        String expected = project.getProviders().gradleProperty("kotlinNnVersion").getOrElse(actual);
        if (!actual.equals(expected))
            throw new GradleException("Requested Kotlin/nn " + expected + ", but the checkout provides " + actual);
        ConsoleExtension ext = project.getExtensions().create("kotlinNn", ConsoleExtension.class);
        String host = System.getProperty("os.name").startsWith("Windows") ? "windows" : "linux";
        File installed = new File(project.getGradle().getGradleUserHomeDir(), "kotlin-nn/kotlin-native-prebuilt-" + host + "-x86_64-2.5.0");
        directory(project, ext.getKonanHome(), "konanHome", "KONAN_HOME");
        if (!ext.getKonanHome().isPresent()) ext.getKonanHome().convention(project.getLayout().getProjectDirectory().dir(installed.getAbsolutePath()));
        directory(project, ext.getLlvmHome(), "llvmHome", "KNN_LLVM_HOME");
        directory(project, ext.getLlvmTools(), "llvmTools", "KNN_LLVM_TOOLS");
        directory(project, ext.getSdk(), "nnSdk", "NN_SDK");
        directory(project, ext.getGnuHeaders(), "gnuHeaders", "KNN_GNU_HEADERS");
        directory(project, ext.getSysroot(), "sysroot", "KNN_SYSROOT");
        var prepare = project.getTasks().register("prepareKotlinNn", PrepareKit.class, task -> {
            task.getDestination().set(project.getLayout().getBuildDirectory().dir("kotlinNn/kit"));
            task.getInputs().property("kitVersion", actual);
        });
        for (String name : List.of("nx", "nn")) {
            Target target = ext.target(name);
            target.getSources().from("src/commonMain/kotlin", "src/" + name + "Main/kotlin");
            var libraries = project.getConfigurations().create(name + "Klibs", c -> {
                c.setCanBeConsumed(false);
                c.setCanBeResolved(true);
                c.getAttributes().attribute(TARGET, name);
            });
            var elements = project.getConfigurations().create(name + "KlibElements", c -> {
                c.setCanBeConsumed(true);
                c.setCanBeResolved(false);
                c.getAttributes().attribute(TARGET, name);
                c.extendsFrom(libraries);
            });
            var output = project.getLayout().getBuildDirectory().file(ext.getBaseName().map(
                    base -> "kotlinNn/" + name + "/" + base + ".klib"));
            elements.getOutgoing().artifact(output, artifact -> artifact.builtBy(name + "Klib"));
            target.getLibraries().from(libraries);
            project.afterEvaluate(p -> register(p, ext, name, prepare));
        }
    }

    private static void tool(JavaExec task, ConsoleExtension ext, File kit, String main) {
        File home = ext.getKonanHome().get().getAsFile();
        File properties = new File(home, "konan/konan.properties");
        task.doFirst(ignored -> validateHome(home, properties));
        task.setGroup("Kotlin/nn");
        task.getInputs().files(properties);
        task.classpath(new File(kit, "tools/nn-compiler.jar"), new File(home, "konan/lib/kotlin-native-compiler-embeddable.jar"));
        task.getMainClass().set(main);
        task.systemProperty("konan.home", home);
        task.jvmArgs("-XX:TieredStopAtLevel=1", "-ea");
        task.setMaxHeapSize("3g");
        task.workingDir(new File(kit, "nn"));
    }

    private static void validateHome(File home, File properties) {
        Properties version = new Properties();
        try (var stream = Files.newInputStream(properties.toPath())) {
            version.load(stream);
        } catch (IOException e) { throw new GradleException("Cannot read " + properties + ". Run installKonan in the fork or set KONAN_HOME.", e); }
        if (!"2.5.0".equals(version.getProperty("compilerVersion")))
            throw new GradleException("This plugin requires Kotlin/Native 2.5.0 at " + home);
    }

    private static void indexed(JavaExec task, String key, List<String> values) {
        for (int i = 0; i < values.size(); i++) task.systemProperty(key + "." + i, values.get(i));
    }

    private static void put(JavaExec task, String key, Provider<?> value) {
        if (value.isPresent()) task.systemProperty(key, value.get().toString());
    }

    private static void nativeTool(JavaExec task, ConsoleExtension ext, File kit, String name, String main) {
        tool(task, ext, kit, "nn." + main + "Kt");
        Target t = ext.target(name);
        Clang c = t.options();
        if (!ext.getLlvmHome().isPresent() || !t.getSdk().isPresent()
                || t.getGnuHeaders().isPresent() == t.getSysroot().isPresent())
            task.doFirst(ignored -> { throw new GradleException(name + " requires llvmHome, sdk and exactly one of sysroot or gnuHeaders"); });
        // K/N's essentials toolchain omits several standalone LLVM utilities.
        if (ext.getLlvmTools().isPresent()) {
            File bin = ext.getLlvmTools().get().getAsFile();
            String key = task.getEnvironment().keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
            task.environment(key, bin + File.pathSeparator + task.getEnvironment().getOrDefault(key, ""));
            task.getInputs().property("llvmTools", bin.getAbsolutePath());
            task.getInputs().files(ext.getLlvmTools().get().getAsFileTree().matching(pattern ->
                    pattern.include("llvm-link*", "llvm-nm*", "llvm-dis*", "llvm-readelf*", "llvm-readobj*")));
        }
        put(task, "llvmHome", ext.getLlvmHome());
        put(task, "llvmLink", ext.getLlvmLink());
        put(task, "jobs", ext.getJobs());
        put(task, "nnSdk", t.getSdk());
        put(task, "sysroot", t.getSysroot());
        put(task, "gnuHeaders", t.getGnuHeaders());
        put(task, "clang", c.getExecutable());
        put(task, "targetTriple." + name, c.getTriple());
        put(task, "targetCpu." + name, c.getCpu());
        put(task, "executeOnly." + name, c.getExecuteOnly());
        put(task, "framePointers." + name, c.getFramePointers());
        put(task, "functionSections." + name, c.getFunctionSections());
        put(task, "dataSections." + name, c.getDataSections());
        task.systemProperty("targetCpuFeatures." + name, String.join(",", c.getFeatures().get()));
        indexed(task, "clangArgs." + name, c.driver());
        indexed(task, "cc1Args." + name, c.codegen());
        if (!main.equals("RuntimeBuild")) {
            put(task, "cc1Executable." + name, c.getCc1Executable());
            if (c.getCc1Executable().isPresent()) task.getInputs().file(c.getCc1Executable());
        }
        task.getInputs().properties(task.getSystemProperties());
        task.getInputs().file(new File(kit, "konan/konan.properties"));
    }

    private static void register(Project p, ConsoleExtension ext, String name, TaskProvider<PrepareKit> prepare) {
        var tasks = p.getTasks();
        File kit = prepare.get().getDestination().get().getAsFile();
        Target target = ext.target(name);
        String base = ext.getBaseName().get();
        if (!base.matches("[a-zA-Z_][a-zA-Z0-9_]*")) throw new GradleException("Invalid C library name: " + base);
        File dest = p.getLayout().getBuildDirectory().dir("kotlinNn/" + name).get().getAsFile();
        File stdlib = new File(kit, "stdlib");
        File klib = new File(dest, base + ".klib");
        File rt = new File(dest, "runtime");
        File bin = new File(dest, "static");
        var compile = tasks.register(name + "Klib", JavaExec.class, task -> {
            task.dependsOn(prepare);
            tool(task, ext, kit, "org.jetbrains.kotlin.cli.utilities.MainKt");
            var sources = target.getSources().getAsFileTree().matching(pattern -> pattern.include("**/*.kt"));
            task.getInputs().files(sources, target.getLibraries(), stdlib);
            task.getInputs().property("flags", target.getCompilerArgs());
            task.getOutputs().file(klib);
            task.args("konanc", "-target", name, "-produce", "library", "-nostdlib", "-library", stdlib, "-o", klib);
            for (String arg : target.getCompilerArgs().get()) {
                if (arg.matches("(-target|-produce|-p|-o|-output|-library|-l|-Xinclude|-Xoverride-konan-properties|-Xmanifest-native-targets|-Xruntime)(=.*)?") || arg.startsWith("@"))
                    throw new GradleException("Use the target and libraries DSL instead of " + arg);
            }
            task.args(target.getCompilerArgs().get());
            task.doFirst(ignored -> {
                target.getLibraries().forEach(file -> task.args("-library", file));
                // A response file avoids the Windows process command line limit.
                File list = new File(task.getTemporaryDir(), "kotlin.args");
                var paths = sources.getFiles().stream().map(File::getAbsolutePath).sorted()
                        .map(path -> "\"" + path.replace(File.separatorChar, '/').replace("\"", "\\\"") + "\"").toList();
                if (paths.isEmpty()) throw new GradleException("No Kotlin sources for " + name);
                try { Files.write(list.toPath(), paths, StandardCharsets.UTF_8); }
                catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                task.args("@" + list);
            });
        });

        var runtime = tasks.register(name + "Runtime", JavaExec.class, task -> {
            task.dependsOn(prepare);
            nativeTool(task, ext, kit, name, "RuntimeBuild");
            task.getInputs().dir(new File(kit, "runtime/src"));
            if (target.getSdk().isPresent()) task.getInputs().dir(target.getSdk().dir("include"));
            task.getInputs().files(target.options().getIncludeDirs(), target.options().getSystemIncludeDirs());
            if (target.getGnuHeaders().isPresent()) {
                task.getInputs().dir(target.getGnuHeaders().dir("include"));
                task.getInputs().dir(target.getGnuHeaders().dir("sysroot/usr/include"));
            } else if (target.getSysroot().isPresent()) task.getInputs().dir(target.getSysroot());
            if (target.options().getExecutable().isPresent()) task.getInputs().file(target.options().getExecutable());
            if (ext.getLlvmLink().isPresent()) task.getInputs().file(ext.getLlvmLink());
            if (ext.getLlvmHome().isPresent()) task.getInputs().dir(ext.getLlvmHome().dir("bin"));
            task.getOutputs().dir(rt);
            task.args(name, rt);
        });

        var link = tasks.register(name + "Static", JavaExec.class, task -> {
            task.dependsOn(compile, runtime);
            nativeTool(task, ext, kit, name, "NativeDriver");
            put(task, "gc." + name, target.getGc());
            put(task, "gcSchedulerType." + name, target.getGcSchedulerType());
            task.getInputs().property("collector", target.getGc());
            task.getInputs().property("scheduler", target.getGcSchedulerType());
            if (ext.getLlvmHome().isPresent()) task.getInputs().dir(ext.getLlvmHome().dir("bin"));
            task.getInputs().files(klib, target.getLibraries(), stdlib, rt);
            task.getInputs().property("baseName", base);
            task.getInputs().property("flags", target.getLinkArgs());
            task.getOutputs().dir(bin);
            task.args(name, rt, stdlib, klib, new File(bin, base));
            for (String arg : target.getLinkArgs().get()) {
                if (arg.matches("(-library|-l)(=.*)?") || arg.startsWith("@"))
                    throw new GradleException("Declare KLIB dependencies via libraries or " + name + "Klibs");
            }
            task.args(target.getLinkArgs().get());
            task.doFirst(ignored -> target.getLibraries().forEach(file -> task.args("-library", file)));
        });
        tasks.register(name + "RuntimeProbe", JavaExec.class, task -> {
            task.dependsOn(prepare);
            nativeTool(task, ext, kit, name, "RuntimeProbe");
            for (String key : List.of("threadArchive." + name, "osArchive." + name))
                java.util.Optional.ofNullable(p.getProviders().gradleProperty(key).getOrNull()).ifPresent(path -> task.systemProperty(key, p.file(path)));
            task.args(name, new File(dest, "probe"));
        });
        tasks.named("check", task -> task.dependsOn(compile));
        tasks.named("assemble", task -> task.dependsOn(link));
    }
}
