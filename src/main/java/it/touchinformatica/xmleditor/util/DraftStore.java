package it.touchinformatica.xmleditor.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.EnumSet;
import java.util.Optional;

/**
 * Bozze di recupero per documenti con modifiche non salvate.
 *
 * <p>Ogni bozza è un file sotto la home dell'utente (`~/.xmleditor/drafts`),
 * nominato con l'hash del path del documento e preceduto da una piccola
 * intestazione (encoding, fine riga, mtime del file sorgente). Su filesystem
 * POSIX cartella e file sono creati con permessi riservati al proprietario:
 * le bozze possono contenere dati sensibili, come i documenti stessi.</p>
 */
public final class DraftStore {

    public record Draft(String content, String encoding, String lineEnding,
                        long sourceModifiedMillis, long draftModifiedMillis) {}

    private static final String HEADER = "#xmleditor-draft-v1";

    private DraftStore() {}

    public static Path defaultDir() {
        return Path.of(System.getProperty("user.home"), ".xmleditor", "drafts");
    }

    public static void save(Path target, String content, String encoding, String lineEnding,
                            long sourceModifiedMillis) throws IOException {
        save(defaultDir(), target, content, encoding, lineEnding, sourceModifiedMillis);
    }

    public static void save(Path draftDir, Path target, String content, String encoding,
                            String lineEnding, long sourceModifiedMillis) throws IOException {
        Files.createDirectories(draftDir);
        restrictPermissions(draftDir, true);
        Path file = draftFile(draftDir, target);
        String body = HEADER + "\n"
            + "sourceModified=" + sourceModifiedMillis + "\n"
            + "encoding=" + (encoding == null ? "UTF-8" : encoding) + "\n"
            + "lineEnding=" + (lineEnding == null ? "LF" : lineEnding) + "\n"
            + "---\n"
            + (content == null ? "" : content);
        Path tmp = Files.createTempFile(draftDir, ".draft-", ".tmp");
        try {
            Files.writeString(tmp, body, StandardCharsets.UTF_8);
            restrictPermissions(tmp, false);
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

    public static Optional<Draft> load(Path target) {
        return load(defaultDir(), target);
    }

    public static Optional<Draft> load(Path draftDir, Path target) {
        Path file = draftFile(draftDir, target);
        if (!Files.isRegularFile(file)) return Optional.empty();
        try {
            String body = Files.readString(file, StandardCharsets.UTF_8);
            String[] lines = body.split("\n", 6);
            if (lines.length < 6 || !HEADER.equals(lines[0]) || !"---".equals(lines[4])) {
                return Optional.empty();
            }
            long sourceModified = 0;
            String encoding = "UTF-8";
            String lineEnding = "LF";
            for (int i = 1; i <= 3; i++) {
                String[] kv = lines[i].split("=", 2);
                if (kv.length != 2) continue;
                switch (kv[0]) {
                    case "sourceModified" -> {
                        try { sourceModified = Long.parseLong(kv[1]); } catch (NumberFormatException ignored) { }
                    }
                    case "encoding" -> encoding = kv[1];
                    case "lineEnding" -> lineEnding = kv[1];
                    default -> { }
                }
            }
            long draftModified = Files.getLastModifiedTime(file).toMillis();
            return Optional.of(new Draft(lines[5], encoding, lineEnding, sourceModified, draftModified));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    public static void delete(Path target) {
        delete(defaultDir(), target);
    }

    public static void delete(Path draftDir, Path target) {
        try {
            Files.deleteIfExists(draftFile(draftDir, target));
        } catch (IOException ignored) {
            // Una bozza residua verrà sovrascritta al prossimo salvataggio.
        }
    }

    static Path draftFile(Path draftDir, Path target) {
        return draftDir.resolve(keyFor(target) + ".draft");
    }

    static String keyFor(Path target) {
        String absolute = target.toAbsolutePath().normalize().toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(absolute.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(absolute.hashCode());
        }
    }

    private static void restrictPermissions(Path path, boolean directory) {
        try {
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(path, directory
                    ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Filesystem senza viste POSIX: restano i default della home utente.
        }
    }
}
