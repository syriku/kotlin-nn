plugins { id("io.github.syriku.kotlin-nn") }

kotlinNn {
    // Machine-specific defaults come from KONAN_HOME, KNN_LLVM_HOME, NN_SDK,
    // and one of KNN_SYSROOT or KNN_GNU_HEADERS. Override in the DSL as needed.
    // sdk.set(file("D:/sdk/nnsdk"))
    // llvmHome.set(file("D:/tools/llvm-21"))
    // sysroot.set(file("D:/sdk/sysroot"))
    // llvmTools.set(file("D:/tools/llvm-21/bin"))
    // llvmLink.set(file("D:/tools/llvm-21/bin/llvm-link.exe"))
    jobs.set(4)
    baseName.set("game")

    nx {
        // libraries.from(files("libs/nx/logic.klib"))
        gc.set("stwms")
        gcSchedulerType.set("manual")
        clang {
            cpu.set("cortex-a57")
            executeOnly.set(false)
            framePointers.set(true)
            strictAliasing.set(false)
        }
    }
    nn {
        // sdk.set(file("D:/sdk/second-generation"))
        // sysroot.set(file("D:/sdk/second-generation/sysroot"))
        clang {
            cpu.set("cortex-a78c")
            executeOnly.set(true)
            framePointers.set(true)
            strictAliasing.set(false)
            functionSections.set(true)
            dataSections.set(true)
            cxxStandard.set("c++17")
            optimization.set("2")
            // executable.set(file("D:/tools/llvm-21/bin/clang++.exe"))
            // cc1Executable.set(file("D:/tools/llvm-21/bin/clang++.exe"))
            // features.addAll("+reserve-x18", "-lse")
            // includeDirs.from(file("host/include"))
            // systemIncludeDirs.from(file("third_party/include"))
            // defines.put("KONAN_NN_HOST_LOG", "1")
            // msExtensions.set(true)
            // extraArgs.add("-Wno-unused-parameter")
            // cc1Args.add("-fno-use-cxa-atexit")
        }
    }
}
