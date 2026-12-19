/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package io.github.syriku.knn;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.file.*;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.*;

import javax.inject.Inject;
import java.util.*;

public abstract class ConsoleExtension {
    public abstract DirectoryProperty getKonanHome();
    public abstract DirectoryProperty getLlvmHome();
    public abstract DirectoryProperty getLlvmTools();
    public abstract DirectoryProperty getSdk();
    public abstract DirectoryProperty getSysroot();
    public abstract DirectoryProperty getGnuHeaders();
    public abstract RegularFileProperty getLlvmLink();
    public abstract Property<Integer> getJobs();
    public abstract Property<String> getBaseName();
    private final Target nx;
    private final Target nn;

    @Inject
    public ConsoleExtension(ObjectFactory objects) {
        nx = objects.newInstance(Target.class);
        nn = objects.newInstance(Target.class);
        getBaseName().convention("game");
        for (Target target : List.of(nx, nn)) {
            target.getSdk().convention(getSdk());
            target.getSysroot().convention(getSysroot());
            target.getGnuHeaders().convention(getGnuHeaders());
            target.getGc().convention("stwms");
            target.getGcSchedulerType().convention("manual");
        }
    }

    public void nx(Action<? super Target> configure) { configure.execute(nx); }
    public void nn(Action<? super Target> configure) { configure.execute(nn); }
    Target target(String name) { return name.equals("nx") ? nx : nn; }

    public abstract static class Target {
        public abstract DirectoryProperty getSdk();
        public abstract DirectoryProperty getSysroot();
        public abstract DirectoryProperty getGnuHeaders();
        public abstract Property<String> getGc();
        public abstract Property<String> getGcSchedulerType();
        public abstract ConfigurableFileCollection getSources();
        public abstract ConfigurableFileCollection getLibraries();
        public abstract ListProperty<String> getCompilerArgs();
        public abstract ListProperty<String> getLinkArgs();
        private final Clang clang;

        @Inject
        public Target(ObjectFactory objects) { clang = objects.newInstance(Clang.class); }

        public void clang(Action<? super Clang> configure) { configure.execute(clang); }
        Clang options() { return clang; }
    }

    public abstract static class Clang {
        public abstract RegularFileProperty getExecutable();
        public abstract RegularFileProperty getCc1Executable();
        public abstract Property<String> getTriple();
        public abstract Property<String> getCpu();
        public abstract ListProperty<String> getFeatures();
        public abstract Property<Boolean> getExecuteOnly();
        public abstract Property<String> getCxxStandard();
        public abstract Property<String> getOptimization();
        public abstract Property<Boolean> getFramePointers();
        public abstract Property<Boolean> getStrictAliasing();
        public abstract Property<Boolean> getMsExtensions();
        public abstract Property<Boolean> getFunctionSections();
        public abstract Property<Boolean> getDataSections();
        public abstract ConfigurableFileCollection getIncludeDirs();
        public abstract ConfigurableFileCollection getSystemIncludeDirs();
        public abstract MapProperty<String, String> getDefines();
        public abstract ListProperty<String> getExtraArgs();
        public abstract ListProperty<String> getCc1Args();

        private static void validate(List<String> args) {
            for (String arg : args) {
                if (arg.isBlank() || arg.startsWith("@") || arg.startsWith("-Xclang")
                        || arg.matches("(-+target.*|-triple.*|-m(cpu|arch|tune|execute-only|no-execute-only|relocation-model).*"
                        + "|-f(no-)?(pic|PIC|pie|PIE|exceptions|rtti|lto).*|--sysroot.*|-isysroot.*|-cc1|-emit-.*|-o|-c|-x|-S|-E)"))
                    throw new GradleException("Flag conflicts with the target, ABI or output mode: " + arg);
            }
        }

        List<String> driver() {
            List<String> args = new ArrayList<>();
            if (getCxxStandard().isPresent()) args.add("-std=" + getCxxStandard().get());
            if (getOptimization().isPresent()) args.add("-O" + getOptimization().get());
            if (getFramePointers().isPresent()) args.add(getFramePointers().get() ? "-fno-omit-frame-pointer" : "-fomit-frame-pointer");
            if (getStrictAliasing().isPresent()) args.add(getStrictAliasing().get() ? "-fstrict-aliasing" : "-fno-strict-aliasing");
            if (getMsExtensions().isPresent()) args.add(getMsExtensions().get() ? "-fms-extensions" : "-fno-ms-extensions");
            if (getFunctionSections().isPresent()) args.add(getFunctionSections().get() ? "-ffunction-sections" : "-fno-function-sections");
            if (getDataSections().isPresent()) args.add(getDataSections().get() ? "-fdata-sections" : "-fno-data-sections");
            getIncludeDirs().forEach(dir -> args.add("-I" + dir));
            getSystemIncludeDirs().forEach(dir -> { args.add("-isystem"); args.add(dir.toString()); });
            getDefines().get().forEach((k, v) -> args.add("-D" + k + (v.isEmpty() ? "" : "=" + v)));
            validate(getExtraArgs().get());
            args.addAll(getExtraArgs().get());
            return args;
        }

        List<String> codegen() {
            List<String> args = new ArrayList<>();
            if (getFramePointers().isPresent()) args.add("-mframe-pointer=" + (getFramePointers().get() ? "non-leaf" : "none"));
            validate(getCc1Args().get());
            args.addAll(getCc1Args().get());
            return args;
        }
    }
}
