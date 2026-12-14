package it.touchinformatica.xmleditor.util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Ripristino della sessione: ricorda quali file erano aperti nelle schede,
 * così al riavvio l'applicazione può riaprirli (le posizioni del cursore
 * sono già gestite da `LastPositionManager`).
 */
public final class SessionManager {

    private static final String PREF_COUNT = "session_count";
    private static final String PREF_PREFIX = "session_";
    private static final int MAX_SESSION_FILES = 20;

    private static final Preferences PREFS = Preferences.userNodeForPackage(SessionManager.class);

    private SessionManager() {}

    public static void save(List<Path> openFiles) {
        List<Path> distinct = new ArrayList<>();
        for (Path p : openFiles) {
            if (p == null) continue;
            Path absolute = p.toAbsolutePath().normalize();
            if (!distinct.contains(absolute)) distinct.add(absolute);
            if (distinct.size() >= MAX_SESSION_FILES) break;
        }
        PREFS.putInt(PREF_COUNT, distinct.size());
        for (int i = 0; i < MAX_SESSION_FILES; i++) {
            if (i < distinct.size()) {
                PREFS.put(PREF_PREFIX + i, distinct.get(i).toString());
            } else {
                PREFS.remove(PREF_PREFIX + i);
            }
        }
    }

    public static List<Path> load() {
        int count = PREFS.getInt(PREF_COUNT, 0);
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String stored = PREFS.get(PREF_PREFIX + i, null);
            if (stored == null) continue;
            Path p = Path.of(stored).toAbsolutePath().normalize();
            if (Files.isRegularFile(p) && !files.contains(p)) files.add(p);
        }
        return List.copyOf(files);
    }

    public static void clear() {
        save(List.of());
    }
}
