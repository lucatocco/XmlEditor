package it.touchinformatica.xmleditor.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** Verifica che i parser non leggano file locali tramite entità esterne (XXE). */
class SecureXmlParsingTest {

    @Test
    @DisplayName("un'entità esterna non può leggere un file locale")
    void externalEntitiesAreNotResolved(@TempDir Path dir) throws Exception {
        Path secret = Files.writeString(dir.resolve("secret.txt"), "SEGRETO");
        String xml = "<?xml version=\"1.0\"?>"
            + "<!DOCTYPE r [<!ENTITY xxe SYSTEM \"" + secret.toUri() + "\">]>"
            + "<r>&xxe;</r>";

        StringBuilder seen = new StringBuilder();
        try {
            SecureXmlParsing.newSecureSAXParser().parse(new InputSource(new StringReader(xml)),
                new DefaultHandler() {
                    @Override
                    public void characters(char[] ch, int start, int length) {
                        seen.append(ch, start, length);
                    }
                });
        } catch (SAXException refused) {
            // Il parser può anche rifiutare l'entità: in entrambi i casi il file
            // non deve finire nel documento.
            return;
        }
        assertFalse(seen.toString().contains("SEGRETO"), "l'entità esterna è stata risolta");
    }
}
