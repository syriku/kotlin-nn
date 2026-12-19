/*
 * Use of this source code is governed by the Apache 2.0 license in license/LICENSE.txt.
 */
package io.github.syriku.knn;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.*;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;

@DisableCachingByDefault(because = "Extracting the plugin resource is cheaper than transferring it")
public abstract class PrepareKit extends DefaultTask {
    @OutputDirectory public abstract DirectoryProperty getDestination();
    @Inject protected abstract FileSystemOperations getFiles();

    @TaskAction
    public void prepare() throws IOException {
        Path root = getDestination().get().getAsFile().toPath();
        getFiles().delete(spec -> spec.delete(root.toFile()));
        try (var stream = new ZipInputStream(PrepareKit.class.getResourceAsStream("/console-kit.zip"))) {
            for (ZipEntry entry; (entry = stream.getNextEntry()) != null;) {
                if (entry.isDirectory()) continue;
                Path file = root.resolve(entry.getName()).normalize();
                if (!file.startsWith(root)) throw new IOException("Invalid kit entry: " + entry.getName());
                Files.createDirectories(file.getParent());
                Files.copy(stream, file);
            }
        }
    }
}
