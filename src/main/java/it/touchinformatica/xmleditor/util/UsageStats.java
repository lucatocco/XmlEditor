package it.touchinformatica.xmleditor.util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.prefs.Preferences;

/** One opt-in signal per local profile and UTC day, without a profile ID. */
public final class UsageStats {
    private static final Preferences PREFS = Preferences.userNodeForPackage(UsageStats.class).node("usage");
    private static final URI ENDPOINT = URI.create("https://touchinformatica.it/api/xmleditor/usage-v1");

    private UsageStats() {}

    public static boolean enabled() {
        return PREFS.getBoolean("enabled", false);
    }

    public static void setEnabled(boolean enabled) {
        PREFS.putBoolean("enabled", enabled);
        if (enabled) onLaunch();
    }

    public static void onLaunch() {
        if (enabled() && !Boolean.getBoolean("xmleditor.offline"))
            Thread.startVirtualThread(UsageStats::send);
    }

    private static synchronized void send() {
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        String last = PREFS.get("last", "");
        if (last.equals(today) || !enabled()) return;
        try {
            var timeout = Duration.ofSeconds(6);
            var request = HttpRequest.newBuilder(ENDPOINT).timeout(timeout)
                .header("User-Agent", "XmlEditor")
                .POST(HttpRequest.BodyPublishers.ofString(last.isEmpty() ? "1" : "0")).build();
            try (var client = HttpClient.newBuilder().connectTimeout(timeout).build()) {
                if (enabled() && client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 204)
                    PREFS.put("last", today);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | RuntimeException ignored) {
            // Optional statistics must never interrupt editing.
        }
    }
}
