package it.touchinformatica.xmleditor.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Il rischio del multilingua è che una lingua resti indietro rispetto all'altra:
 * questi test lo trasformano in una build rossa invece che in un menu con dentro
 * una chiave grezza tipo "menu.file.open".
 */
class I18nTest {

    private static final String BUNDLE = "it.touchinformatica.xmleditor.i18n.messages";

    private final String originale = I18n.getLanguage();

    @AfterEach
    void ripristina() {
        I18n.setLanguage(originale);
    }

    private ResourceBundle bundleOf(Locale locale) {
        return ResourceBundle.getBundle(BUNDLE, locale,
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
    }

    private Set<String> keysOf(Locale locale) {
        return new TreeSet<>(bundleOf(locale).keySet());
    }

    private List<Locale> availableLocales() {
        return I18n.AVAILABLE.stream().map(l -> Locale.of(l.code())).toList();
    }

    @Test
    @DisplayName("ogni lingua disponibile ha esattamente le stesse chiavi dell'inglese")
    void languagesHaveSameKeys() {
        Set<String> en = keysOf(Locale.ENGLISH);

        for (Locale locale : availableLocales()) {
            if (locale.equals(Locale.ENGLISH)) continue;
            Set<String> keys = keysOf(locale);

            Set<String> mancanti = new TreeSet<>(en); mancanti.removeAll(keys);
            Set<String> extra = new TreeSet<>(keys); extra.removeAll(en);

            assertTrue(mancanti.isEmpty(),
                "chiavi senza traduzione in " + locale + ": " + mancanti);
            assertTrue(extra.isEmpty(),
                "chiavi presenti solo in " + locale + ": " + extra);
        }
    }

    @Test
    @DisplayName("nessun testo è rimasto vuoto in nessuna lingua")
    void noEmptyTranslations() {
        for (Locale locale : availableLocales()) {
            ResourceBundle b = bundleOf(locale);
            for (String key : b.keySet()) {
                assertFalse(b.getString(key).isBlank(),
                    "testo vuoto per " + key + " in " + locale);
            }
        }
    }

    @Test
    @DisplayName("i segnaposto {0} coincidono in ogni lingua")
    void placeholdersMatch() {
        ResourceBundle en = bundleOf(Locale.ENGLISH);

        for (Locale locale : availableLocales()) {
            if (locale.equals(Locale.ENGLISH)) continue;
            ResourceBundle other = bundleOf(locale);
            for (String key : en.keySet()) {
                assertEquals(placeholders(en.getString(key)), placeholders(other.getString(key)),
                    "segnaposto diversi per la chiave " + key + " in " + locale);
            }
        }
    }

    private Set<String> placeholders(String text) {
        Set<String> found = new TreeSet<>();
        var m = java.util.regex.Pattern.compile("\\{(\\d+)\\}").matcher(text);
        while (m.find()) found.add(m.group(1));
        return found;
    }

    @Test
    @DisplayName("il cambio di lingua restituisce testi diversi")
    void switchingLanguageChangesText() {
        I18n.setLanguage("en");
        String english = I18n.t("menu.file.open");

        assertTrue(I18n.setLanguage("it"));
        assertNotEquals(english, I18n.t("menu.file.open"));
        assertEquals("Apri…", I18n.t("menu.file.open"));
    }

    @Test
    @DisplayName("ogni lingua dichiarata in AVAILABLE si può selezionare e traduce")
    void everyAvailableLanguageIsSelectable() {
        I18n.setLanguage("en");
        String english = I18n.t("menu.file.open");

        for (I18n.Language lang : I18n.AVAILABLE) {
            if (lang.code().equals("en")) continue;
            assertTrue(I18n.setLanguage(lang.code()), "lingua non selezionabile: " + lang.code());
            String text = I18n.t("menu.file.open");
            assertNotEquals(english, text, "testo inglese rimasto in " + lang.code());
            assertNotEquals("menu.file.open", text, "chiave grezza in " + lang.code());
            I18n.setLanguage("en");
        }
    }

    @Test
    @DisplayName("una lingua sconosciuta viene ignorata")
    void ignoresUnknownLanguage() {
        I18n.setLanguage("en");

        assertFalse(I18n.setLanguage("xx"));
        assertEquals("en", I18n.getLanguage());
    }

    @Test
    @DisplayName("i segnaposto vengono sostituiti dagli argomenti")
    void formatsArguments() {
        I18n.setLanguage("en");

        assertEquals("Saved: /tmp/a.xml", I18n.t("log.saved", "/tmp/a.xml"));
        assertTrue(I18n.t("status.caret", 1, 2, 3, "UTF-8", "LF").startsWith("Line 1:2"));
    }

    @Test
    @DisplayName("una chiave inesistente restituisce la chiave, senza esplodere")
    void unknownKeyIsVisibleNotFatal() {
        assertEquals("chiave.inventata", I18n.t("chiave.inventata"));
    }
}
