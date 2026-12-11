package com.javaassistant.ingest;

import com.javaassistant.diagnostics.ArtifactMetadata;
import com.javaassistant.diagnostics.ArtifactType;
import com.javaassistant.diagnostics.InputArtifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * Loads one GC log from disk.
 */
public class ArtifactLoader {

    public InputArtifact load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("File not found: " + path);
        }
        String content = Files.readString(path);
        if (!content.contains("GC(")) {
            throw new IOException("Not a GC log written with -Xlog:gc: " + path);
        }
        ArtifactMetadata metadata = new ArtifactMetadata(
            path.toString(),
            path.getFileName().toString(),
            content.length(),
            LocalDateTime.now(),
            Map.of()
        );
        return new InputArtifact(ArtifactType.GC_LOG, metadata, content);
    }
}
