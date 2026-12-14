package it.touchinformatica.xmleditor.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * Ricerca testuale ricorsiva in una cartella: restituisce riga, colonna
 * e anteprima per ogni occorrenza, saltando file troppo grandi e
 * directory illeggibili invece di fallire.
 */
public final class FileSearchService {

    public record Match(Path file, int line, int column, String snippet) {}

    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int MAX_SNIPPET = 160;

    public List<Match> search(Path folder, String query, boolean caseSensitive, int maxMatches)
            throws IOException {
        if (query == null || query.isBlank()) return List.of();
        if (!Files.isDirectory(folder)) throw new IOException("Not a directory: " + folder);

        List<Match> results = new ArrayList<>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES) {
                    return FileVisitResult.CONTINUE;
                }
                try {
                    String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                    String[] lines = text.split("\r\n|\r|\n", -1);
                    for (int lineNo = 0; lineNo < lines.length && results.size() < maxMatches; lineNo++) {
                        String line = lines[lineNo];
                        int idx = 0;
                        while (idx + query.length() <= line.length() && results.size() < maxMatches) {
                            if (line.regionMatches(!caseSensitive, idx, query, 0, query.length())) {
                                results.add(new Match(file, lineNo + 1, idx + 1, abbreviate(line.trim())));
                                idx += Math.max(1, query.length());
                            } else {
                                idx++;
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // File sparito o illeggibile durante la scansione: si prosegue.
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return List.copyOf(results);
    }

    private static String abbreviate(String text) {
        return text.length() <= MAX_SNIPPET ? text : text.substring(0, MAX_SNIPPET - 1) + "…";
    }
}
