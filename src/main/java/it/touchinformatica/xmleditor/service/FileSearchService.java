package it.touchinformatica.xmleditor.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ricerca testuale ricorsiva in una cartella: legge i file riga per riga
 * (niente caricamento completo in memoria), restituisce riga, colonna
 * e anteprima per ogni occorrenza, salta file troppo grandi e directory
 * illeggibili invece di fallire.
 */
public final class FileSearchService {

    public record Match(Path file, int line, int column, String snippet) {}

    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int MAX_SNIPPET = 160;

    public List<Match> search(Path folder, String query, boolean caseSensitive, int maxMatches)
            throws IOException, OperationCancelledException {
        return search(folder, query, caseSensitive, maxMatches, () -> false);
    }

    public List<Match> search(Path folder, String query, boolean caseSensitive, int maxMatches,
                              BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        return search(folder, query, caseSensitive, false, maxMatches, cancelled);
    }

    public List<Match> search(Path folder, String query, boolean caseSensitive, boolean regex,
                              int maxMatches, BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        if (query == null || query.isBlank()) return List.of();
        if (!Files.isDirectory(folder)) throw new IOException("Not a directory: " + folder);
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        final Pattern pattern = regex
            ? Pattern.compile(query,
                caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
            : null;   // PatternSyntaxException se la regex è invalida

        List<Match> results = new ArrayList<>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (isCancelled.getAsBoolean() || results.size() >= maxMatches) {
                    return FileVisitResult.TERMINATE;
                }
                if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES) {
                    return FileVisitResult.CONTINUE;
                }
                searchFile(file, query, caseSensitive, pattern, maxMatches, results, isCancelled);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        if (isCancelled.getAsBoolean()) throw new OperationCancelledException();
        return List.copyOf(results);
    }

    private void searchFile(Path file, String query, boolean caseSensitive, Pattern pattern,
                            int maxMatches, List<Match> results, BooleanSupplier cancelled) {
        // ISO-8859-1 mappa i byte 1:1: gli offset in caratteri coincidono con
        // quelli in byte, e i prologhi ASCII restano leggibili per qualunque
        // encoding dichiarato (come nella versione precedente).
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null && results.size() < maxMatches) {
                lineNo++;
                if (cancelled.getAsBoolean()) return;
                if (pattern != null) {
                    Matcher matcher = pattern.matcher(line);
                    while (matcher.find() && results.size() < maxMatches) {
                        results.add(new Match(file, lineNo, matcher.start() + 1,
                            abbreviate(line.trim())));
                    }
                } else {
                    int idx = 0;
                    while (idx + query.length() <= line.length() && results.size() < maxMatches) {
                        if (line.regionMatches(!caseSensitive, idx, query, 0, query.length())) {
                            results.add(new Match(file, lineNo, idx + 1, abbreviate(line.trim())));
                            idx += Math.max(1, query.length());
                        } else {
                            idx++;
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // File sparito o illeggibile durante la scansione: si prosegue.
        }
    }

    private static String abbreviate(String text) {
        return text.length() <= MAX_SNIPPET ? text : text.substring(0, MAX_SNIPPET - 1) + "…";
    }
}
