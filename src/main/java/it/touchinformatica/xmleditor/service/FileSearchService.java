package it.touchinformatica.xmleditor.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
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

    public record ReplaceResult(int filesChanged, int replacements) {}

    private record PlannedReplacement(Path file, Charset charset, String text, int count) {}

    /**
     * Sostituisce in tutti i file corrispondenti, come nella ricerca.
     * Prima raccoglie tutte le modifiche pianificate (se annulli durante la
     * scansione non viene scritto nulla), poi scrive ogni file in modo
     * atomico conservando encoding, BOM e permessi POSIX.
     */
    public ReplaceResult replace(Path folder, String query, String replacement,
                                 boolean caseSensitive, boolean regex, BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        if (query == null || query.isBlank()) return new ReplaceResult(0, 0);
        if (!Files.isDirectory(folder)) throw new IOException("Not a directory: " + folder);
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        int flags = caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        Pattern pattern = Pattern.compile(regex ? query : Pattern.quote(query), flags);

        List<PlannedReplacement> planned = new ArrayList<>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (isCancelled.getAsBoolean()) return FileVisitResult.TERMINATE;
                if (!attrs.isRegularFile() || attrs.size() > MAX_FILE_BYTES) {
                    return FileVisitResult.CONTINUE;
                }
                try {
                    PlannedReplacement p = planReplacement(file, pattern, replacement, regex);
                    if (p != null) planned.add(p);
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
        if (isCancelled.getAsBoolean()) throw new OperationCancelledException();

        int filesChanged = 0;
        int replacements = 0;
        for (PlannedReplacement p : planned) {
            if (isCancelled.getAsBoolean()) throw new OperationCancelledException();
            writeAtomically(p.file(), p.text(), p.charset());
            filesChanged++;
            replacements += p.count();
        }
        return new ReplaceResult(filesChanged, replacements);
    }

    private PlannedReplacement planReplacement(Path file, Pattern pattern, String replacement,
                                               boolean regex) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        Charset charset = detectCharset(bytes);
        String text;
        try {
            text = decodeStrict(bytes, charset);
        } catch (CharacterCodingException e) {
            charset = StandardCharsets.ISO_8859_1;   // accetta qualunque byte, come la ricerca
            text = new String(bytes, charset);
        }

        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) count++;
        if (count == 0) return null;

        String replaced = regex
            ? matcher.reset().replaceAll(replacement)
            : matcher.reset().replaceAll(Matcher.quoteReplacement(replacement));
        if (!charset.newEncoder().canEncode(replaced)) {
            throw new IllegalArgumentException(
                "Replacement is not representable in " + charset.name() + " (" + file + ")");
        }
        return new PlannedReplacement(file, charset, replaced, count);
    }

    private static String decodeStrict(byte[] bytes, Charset charset)
            throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static Charset detectCharset(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 1024), StandardCharsets.ISO_8859_1);
        Matcher m = Pattern.compile(
            "<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']").matcher(head);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim());
            } catch (Exception ignored) { }
        }
        return StandardCharsets.UTF_8;
    }

    private static void writeAtomically(Path file, String text, Charset charset) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir, ".xmleditor-replace-", ".tmp");
        try {
            try {
                Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(file));
            } catch (IOException | UnsupportedOperationException ignored) { }
            Files.writeString(tmp, text, charset);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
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
