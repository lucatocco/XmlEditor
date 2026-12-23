package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test di {@link XmlService}.
 *
 * <p>Coprono i due modi in cui il pretty print ha corrotto documenti reali:
 * l'indentazione che si sommava a ogni esecuzione e i caratteri accentati
 * rovinati sui file non UTF-8.</p>
 */
class XmlServiceTest {

    private final XmlService service = new XmlService();

    // ──────────────────────────────────────────────
    // PRETTY PRINT — INDENTAZIONE
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("Pretty print")
    class PrettyPrint {

        @Test
        @DisplayName("ripetuto sullo stesso documento dà sempre lo stesso risultato")
        void isIdempotent() throws Exception {
            String source = "<?xml version=\"1.0\"?>\n<root>\n    <a>1</a>\n    <b>2</b>\n</root>";

            String first  = service.prettyPrint(source);
            String second = service.prettyPrint(first);
            String third  = service.prettyPrint(second);

            assertEquals(first, second, "la seconda passata ha cambiato il documento");
            assertEquals(second, third, "la terza passata ha cambiato il documento");
        }

        @Test
        @DisplayName("non accumula righe vuote su un documento già indentato")
        void doesNotAddBlankLines() throws Exception {
            String source = "<?xml version=\"1.0\"?>\n<root>\n    <a>1</a>\n    <b>2</b>\n</root>";

            long lines = service.prettyPrint(source).lines().filter(l -> !l.isBlank()).count();

            // dichiarazione + <root> + <a> + <b> + </root>
            assertEquals(5, lines);
        }

        @Test
        @DisplayName("indenta un documento compatto")
        void indentsCompactDocument() throws Exception {
            String result = service.prettyPrint("<r><a x=\"1\">v</a><b><c/></b></r>");

            assertTrue(result.contains("\n    <a x=\"1\">v</a>"), result);
            assertTrue(result.contains("\n        <c/>"), result);
        }

        @Test
        @DisplayName("lascia intatto il contenuto misto")
        void preservesMixedContent() throws Exception {
            String result = service.prettyPrint("<r><p>ciao <b>mondo</b> bello</p></r>");

            assertTrue(result.contains("<p>ciao <b>mondo</b> bello</p>"),
                "il testo attorno al tag è stato spezzato:\n" + result);
        }

        @Test
        @DisplayName("lascia intatte le sezioni CDATA")
        void preservesCdata() throws Exception {
            String result = service.prettyPrint("<r><d><![CDATA[   spazi   ]]></d></r>");

            assertTrue(result.contains("<![CDATA[   spazi   ]]>"), result);
        }

        @Test
        @DisplayName("rispetta xml:space=\"preserve\"")
        void preservesExplicitWhitespace() throws Exception {
            String result = service.prettyPrint("<r><pre xml:space=\"preserve\">  a  b  </pre></r>");

            assertTrue(result.contains("<pre xml:space=\"preserve\">  a  b  </pre>"), result);
        }

        @Test
        @DisplayName("mantiene gli attributi e i namespace")
        void preservesNamespaces() throws Exception {
            String result = service.prettyPrint("<ns:r xmlns:ns=\"http://x\"><ns:a>1</ns:a></ns:r>");

            assertTrue(result.contains("xmlns:ns=\"http://x\""), result);
            assertTrue(result.contains("<ns:a>1</ns:a>"), result);
        }

        @Test
        @DisplayName("un annidamento oltre il default JDK (100) è accettato")
        void acceptsNestingBeyondJdkDefaultLimit() throws Exception {
            int depth = 200;
            String xml = "<a>".repeat(depth) + "x" + "</a>".repeat(depth);

            String result = assertDoesNotThrow(() -> service.prettyPrint(xml));

            assertTrue(result.startsWith("<?xml"), result.substring(0, Math.min(40, result.length())));
            assertTrue(result.contains("x"), "il contenuto è andato perso");
        }

        @Test
        @DisplayName("oltre la soglia il pretty print è in streaming e idempotente")
        void largeDocumentIsStreamed() throws Exception {
            StringBuilder sb = new StringBuilder("<root>");
            for (int i = 0; i < 200_000; i++) {
                sb.append("<item id=\"").append(i).append("\">value ").append(i).append("</item>");
            }
            sb.append("</root>");
            String xml = sb.toString();
            assertTrue(xml.length() > XmlService.STREAMING_PRETTY_THRESHOLD);

            String first = service.prettyPrint(xml);
            String second = service.prettyPrint(first);

            assertEquals(first, second, "il pretty print in streaming non è idempotente");
            assertTrue(first.contains("<item id=\"199999\">value 199999</item>"), "contenuto perso");
            assertTrue(first.lines().mapToInt(String::length).max().orElse(0) < 1000,
                "una riga è rimasta lunghissima");
        }

        @Test
        @DisplayName("in streaming il contenuto misto resta intatto")
        void largeMixedContentIsPreserved() throws Exception {
            String xml = "<root>" + "<p>text <b>x</b> tail</p>".repeat(220_000) + "</root>";
            assertTrue(xml.length() > XmlService.STREAMING_PRETTY_THRESHOLD);

            String result = service.prettyPrint(xml);

            assertTrue(result.contains("<p>text <b>x</b> tail</p>"),
                "il contenuto misto è stato spezzato dall’indentazione");
        }

        @Test
        @DisplayName("il pretty print da file a file coincide con quello in memoria")
        void fileToFileMatchesStringVersion(@TempDir Path dir) throws Exception {
            String xml = "<r><p>ciao <b>mondo</b></p><a x=\"1\">2</a><!--nota--></r>";
            Path input = Files.writeString(dir.resolve("in.xml"), xml, StandardCharsets.UTF_8);
            Path output = dir.resolve("out.xml");

            service.prettyPrint(input, StandardCharsets.UTF_8, output, StandardCharsets.UTF_8,
                () -> false);

            // Su Windows il percorso DOM può usare CRLF: il confronto è sul contenuto.
            assertEquals(service.prettyPrint(xml).replace("\r\n", "\n").replace("\r", "\n"),
                Files.readString(output).replace("\r\n", "\n").replace("\r", "\n"));
        }

        @Test
        @DisplayName("annullando il pretty print da file l’output parziale viene rimosso")
        void fileToFileCancellationRemovesOutput(@TempDir Path dir) throws Exception {
            Path input = Files.writeString(dir.resolve("in.xml"), "<r><a>1</a></r>",
                StandardCharsets.UTF_8);
            Path output = dir.resolve("out.xml");

            assertThrows(OperationCancelledException.class,
                () -> service.prettyPrint(input, StandardCharsets.UTF_8, output,
                    StandardCharsets.UTF_8, () -> true));
            assertFalse(Files.exists(output), "il file di output parziale deve essere rimosso");
        }

        @Test
        @DisplayName("ordina gli attributi per nome senza toccare il resto")
        void sortsAttributes() throws Exception {
            String xml = "<root b=\"2\" a=\"1\"><item z=\"9\" a=\"0\">x</item></root>";

            String result = service.sortAttributes(xml, StandardCharsets.UTF_8);

            assertTrue(result.indexOf("a=\"1\"") < result.indexOf("b=\"2\""), result);
            assertTrue(result.indexOf("a=\"0\"") < result.indexOf("z=\"9\""), result);
            assertTrue(result.contains(">x</item>"), result);
        }

        @Test
        @DisplayName("un documento malformato solleva un'eccezione")
        void rejectsMalformedXml() {
            assertThrows(Exception.class, () -> service.prettyPrint("<r><a></r>"));
        }
    }

    // ──────────────────────────────────────────────
    // PRETTY PRINT — DOCUMENTI NON BEN FORMATI
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("Formattazione di XML non ben formato")
    class Malformed {

        private XmlService.FormatResult format(String xml) throws Exception {
            return service.format(xml, StandardCharsets.UTF_8);
        }

        /** Il contenuto senza spazi: l'unica cosa che la formattazione può cambiare sono gli spazi. */
        private static String withoutWhitespace(String s) {
            return s.replaceAll("\\s+", "");
        }

        @Test
        @DisplayName("un documento ben formato dà lo stesso risultato del pretty print")
        void wellFormedIsUnchanged() throws Exception {
            String xml = "<r><a x=\"1\">v</a><b><c/></b></r>";

            var result = format(xml);

            assertTrue(result.wellFormed());
            assertEquals(service.prettyPrint(xml, StandardCharsets.UTF_8), result.text());
        }

        @Test
        @DisplayName("un tag di chiusura scritto male viene indentato come quello giusto")
        void indentsMisspelledEndTag() throws Exception {
            var result = format("<r><a><b>x</b></a><c>y</cc></r>");

            assertEquals("""
                <r>
                    <a>
                        <b>x</b>
                    </a>
                    <c>y</cc>
                </r>
                """, result.text());
            assertFalse(result.wellFormed());
            assertEquals(5, result.error().getLineNumber(), "l'errore va riferito al testo formattato");
        }

        @Test
        @DisplayName("una & non codificata non impedisce la formattazione")
        void formatsUnescapedAmpersand() throws Exception {
            var result = format("<r><ditta>Rossi & Figli</ditta><piva>01234567890</piva></r>");

            assertEquals("""
                <r>
                    <ditta>Rossi & Figli</ditta>
                    <piva>01234567890</piva>
                </r>
                """, result.text());
            assertFalse(result.wellFormed());
            assertEquals(2, result.error().getLineNumber());
        }

        @Test
        @DisplayName("un elemento mai chiuso resta aperto, senza spostare il resto")
        void keepsUnclosedElement() throws Exception {
            var result = format("<r><a><b>x</b></r>");

            assertEquals("""
                <r>
                    <a>
                        <b>x</b>
                </r>
                """, result.text());
            assertFalse(result.wellFormed());
        }

        @Test
        @DisplayName("un < nel testo resta testo")
        void keepsStrayLessThanAsText() throws Exception {
            var result = format("<r><cond>a < b</cond><x>1</x></r>");

            assertEquals("""
                <r>
                    <cond>a < b</cond>
                    <x>1</x>
                </r>
                """, result.text());
        }

        @Test
        @DisplayName("contenuto misto, CDATA e xml:space restano intatti anche se il documento è rotto")
        void preservesSignificantWhitespace() throws Exception {
            var result = format("<r><p>ciao <b>mondo</b>  bello</p><d><![CDATA[  x  ]]></d>"
                + "<pre xml:space=\"preserve\">  <i/>  </pre><rotto></r>");

            assertTrue(result.text().contains("<p>ciao <b>mondo</b>  bello</p>"), result.text());
            assertTrue(result.text().contains("<d><![CDATA[  x  ]]></d>"), result.text());
            assertTrue(result.text().contains("<pre xml:space=\"preserve\">  <i/>  </pre>"), result.text());
        }

        @Test
        @DisplayName("righe vuote prima della dichiarazione: sistemati gli spazi, il documento è valido")
        void blankLinesBeforeDeclaration() throws Exception {
            var result = format("\n\n<?xml version=\"1.0\"?><r><a>1</a></r>");

            assertTrue(result.wellFormed(), () -> "errore inatteso: " + result.error());
            assertEquals(service.prettyPrint("<?xml version=\"1.0\"?><r><a>1</a></r>",
                StandardCharsets.UTF_8), result.text());
        }

        @Test
        @DisplayName("cambia solo gli spazi, e ripetuta non cambia più nulla")
        void onlyWhitespaceChangesAndIsIdempotent() throws Exception {
            String[] broken = {
                "<r><a><b>x</b></a><c>y</cc></r>",
                "<r><a b=\"1\"<c>x</c></r>",                              // tag senza >
                "<r><a b=\"x>testo</a></r>",                              // virgolette non chiuse
                "<r><!-- commento mai chiuso <a>1</a></r>",
                "<r><a>1</a></r></r><extra/>",                            // chiusure di troppo
                "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<!DOCTYPE r [<!ENTITY e \"<x>\">]>"
                    + "<r><a>Città &e;</a><b attr='>'>2</b><c></r>",
                "  testo fuori <r>\n\n\n   <a>1</a>  </r>  ",
                "<r><a>1</a><b>",                                         // file troncato
            };
            for (String xml : broken) {
                String once  = format(xml).text();
                String twice = format(once).text();

                assertEquals(withoutWhitespace(xml), withoutWhitespace(once),
                    () -> "contenuto alterato per:\n" + xml + "\n→\n" + once);
                assertEquals(once, twice, () -> "una seconda passata cambia ancora:\n" + once);
            }
        }

        @Test
        @DisplayName("un annidamento profondo non esaurisce lo stack del formatter")
        void deepNestingDoesNotOverflow() throws Exception {
            int depth = 2000;
            String xml = "<a>".repeat(depth) + "x" + "</a>".repeat(depth);

            var result = assertDoesNotThrow(() -> format(xml));

            // Su JDK 21 il DOM accetta la profondità e il risultato ha la
            // dichiarazione; su JDK più recenti si ricade nel formatter
            // tollerante. In entrambi i casi niente StackOverflow e contenuto intatto.
            assertTrue(result.text().contains("<a>") && result.text().contains("x"),
                result.text().substring(0, Math.min(20, result.text().length())));
        }

        @Test
        @DisplayName("un documento grande malformato ricade nel formatter tollerante")
        void largeMalformedFallsBackToLenient() throws Exception {
            StringBuilder sb = new StringBuilder("<root>");
            for (int i = 0; i < 400_000; i++) {
                sb.append("<item>v").append(i).append("</item>");
            }
            sb.append("</roott>");
            String xml = sb.toString();
            assertTrue(xml.length() > XmlService.STREAMING_PRETTY_THRESHOLD);

            var result = assertDoesNotThrow(() -> format(xml));

            assertFalse(result.wellFormed());
            assertTrue(result.text().contains("<item>v399999</item>"), "contenuto perso");
        }
    }

    // ──────────────────────────────────────────────
    // PRETTY PRINT — ENCODING
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("Encoding")
    class Encodings {

        private static final Charset LATIN1 = StandardCharsets.ISO_8859_1;

        @Test
        @DisplayName("gli accenti sopravvivono a un documento dichiarato ISO-8859-1")
        void keepsAccentedCharacters() throws Exception {
            String source = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r><n>Città perché è</n></r>";

            String result = service.prettyPrint(source, LATIN1);

            assertTrue(result.contains("Città perché è"),
                "i caratteri accentati sono stati re-interpretati:\n" + result);
        }

        @Test
        @DisplayName("la dichiarazione riporta l'encoding di salvataggio, non quello di partenza")
        void declarationFollowsSaveCharset() throws Exception {
            String source = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r><n>x</n></r>";

            assertTrue(service.prettyPrint(source, LATIN1).startsWith("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>"));
            assertTrue(service.prettyPrint(source, StandardCharsets.UTF_8).startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
        }

        @Test
        @DisplayName("i caratteri non rappresentabili diventano riferimenti numerici")
        void escapesUnrepresentableCharacters() throws Exception {
            // L'euro non esiste in ISO-8859-1: senza escape andrebbe perso al salvataggio
            String result = service.prettyPrint("<r><n>100 €</n></r>", LATIN1);

            assertTrue(result.contains("&#8364;"), result);
            assertFalse(result.contains("€"), result);
        }

        @Test
        @DisplayName("il documento sopravvive al giro completo su disco in ISO-8859-1")
        void survivesDiskRoundTrip(@TempDir Path dir) throws Exception {
            String source = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r><n>Città € 100</n></r>";
            Path file = dir.resolve("fattura.xml");

            Files.writeString(file, service.prettyPrint(source, LATIN1), LATIN1);
            String reread = Files.readString(file, LATIN1);

            assertEquals(service.prettyPrint(source, LATIN1), reread);
            assertTrue(service.prettyPrint(reread, LATIN1).contains("Città"), reread);
        }

        @Test
        @DisplayName("conserva standalone=\"yes\"")
        void keepsStandalone() throws Exception {
            String result = service.prettyPrint("<?xml version=\"1.0\" standalone=\"yes\"?><r><a/></r>");

            assertTrue(result.contains("standalone=\"yes\""), result);
        }
    }

    // ──────────────────────────────────────────────
    // VALIDAZIONE XSD
    // ──────────────────────────────────────────────

    @Nested
    @DisplayName("Validazione XSD")
    class Validation {

        private Path writeSchema(Path dir) throws Exception {
            Path xsd = dir.resolve("nota.xsd");
            Files.writeString(xsd, """
                <?xml version="1.0"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="nota">
                    <xs:complexType>
                      <xs:sequence>
                        <xs:element name="testo" type="xs:string"/>
                      </xs:sequence>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """);
            return xsd;
        }

        @Test
        @DisplayName("un documento conforme è valido")
        void acceptsValidDocument(@TempDir Path dir) throws Exception {
            var result = service.validate("<nota><testo>ciao</testo></nota>", writeSchema(dir));

            assertTrue(result.valid(), () -> "errori inattesi: " + result.errors());
            assertTrue(result.errors().isEmpty());
        }

        @Test
        @DisplayName("un documento non conforme riporta riga e messaggio")
        void reportsErrorPosition(@TempDir Path dir) throws Exception {
            var result = service.validate("<nota><sbagliato>x</sbagliato></nota>", writeSchema(dir));

            assertFalse(result.valid());
            assertFalse(result.errors().isEmpty());
            assertTrue(result.errors().get(0).line() > 0, "riga non riportata");
            assertNotNull(result.errors().get(0).message());
        }

        @Test
        @DisplayName("gli accenti non fanno fallire la validazione di un documento ISO-8859-1")
        void validatesLatin1Document(@TempDir Path dir) throws Exception {
            String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><nota><testo>Città</testo></nota>";

            var result = service.validate(xml, writeSchema(dir));

            assertTrue(result.valid(), () -> "errori inattesi: " + result.errors());
        }

        @Test
        @DisplayName("uno schema inesistente riporta un errore invece di sollevare un'eccezione")
        void handlesMissingSchema(@TempDir Path dir) {
            var result = service.validate("<nota/>", dir.resolve("assente.xsd"));

            assertFalse(result.valid());
            assertTrue(result.errors().get(0).fatal());
            assertTrue(result.schemaBroken());
        }

        // Struttura dei tracciati SDD con intestazione propria: uno schema
        // "contenitore" con namespace personalizzato che importa un tracciato ISO
        private static final String CUSTOM_NS = "urn:PainSDDfh:xsd:$PainSDDfh";
        private static final String ISO_NS    = "urn:iso:std:iso:20022:tech:xsd:pain.008.001.04";

        private static String wrapperSchema(String importedType) {
            return """
                <?xml version="1.0" encoding="utf-8"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           xmlns:ns1="%2$s" xmlns:fh="%1$s"
                           targetNamespace="%1$s" elementFormDefault="qualified">
                  <xs:import schemaLocation="iso.xsd" namespace="%2$s"/>
                  <xs:element name="PainSDDfh">
                    <xs:complexType>
                      <xs:sequence>
                        <xs:element name="FileRef" type="xs:string"/>
                        <xs:element name="CstmrDrctDbtInitn" type="ns1:%3$s"/>
                      </xs:sequence>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """.formatted(CUSTOM_NS, ISO_NS, importedType);
        }

        private static String isoSchema(String body) {
            return """
                <?xml version="1.0" encoding="utf-8"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           targetNamespace="%s" elementFormDefault="qualified">
                  %s
                </xs:schema>
                """.formatted(ISO_NS, body);
        }

        private static final String ISO_TYPE = """
            <xs:complexType name="CustomerDirectDebitInitiationV04">
                <xs:sequence><xs:element name="MsgId" type="xs:string"/></xs:sequence>
              </xs:complexType>""";

        private static final String CUSTOM_NS_DOCUMENT = """
            <?xml version="1.0" encoding="UTF-8"?>
            <AA:PainSDDfh xmlns:AA="urn:PainSDDfh:xsd:$PainSDDfh"
                          xmlns:AB="urn:iso:std:iso:20022:tech:xsd:pain.008.001.04">
              <AA:FileRef>18515</AA:FileRef>
              <AA:CstmrDrctDbtInitn><AB:MsgId>PAIN008-77IVA</AB:MsgId></AA:CstmrDrctDbtInitn>
            </AA:PainSDDfh>
            """;

        @Test
        @DisplayName("un namespace personalizzato con schema importato si valida")
        void validatesCustomNamespaceWithImport(@TempDir Path dir) throws Exception {
            Path wrapper = dir.resolve("PainSDDfh.xsd");
            Files.writeString(wrapper, wrapperSchema("CustomerDirectDebitInitiationV04"));
            Files.writeString(dir.resolve("iso.xsd"), isoSchema(ISO_TYPE));

            var result = service.validate(CUSTOM_NS_DOCUMENT, wrapper);

            assertTrue(result.valid(), () -> "errori inattesi: " + result.errors());
        }

        @Test
        @DisplayName("un import mancante viene segnalato come causa, non solo i tipi non risolti")
        void reportsMissingImportAsCause(@TempDir Path dir) throws Exception {
            Path wrapper = dir.resolve("PainSDDfh.xsd");
            Files.writeString(wrapper, wrapperSchema("CustomerDirectDebitInitiationV04"));
            // iso.xsd non c'è

            var result = service.validate(CUSTOM_NS_DOCUMENT, wrapper);

            assertFalse(result.valid());
            assertTrue(result.schemaBroken());
            var first = result.errors().get(0);
            assertEquals(XmlService.Severity.WARNING, first.severity());
            assertTrue(first.message().contains("iso.xsd"), first::message);
            assertEquals("PainSDDfh.xsd", first.schemaFile());
            assertEquals(5, first.line(), "deve indicare la riga dell'import");
            assertTrue(result.errors().stream().skip(1).allMatch(XmlService.ValidationError::fatal),
                () -> "il tipo non risolto deve seguire come errore: " + result.errors());
        }

        @Test
        @DisplayName("un errore in uno schema importato indica quel file")
        void reportsErrorsInImportedSchema(@TempDir Path dir) throws Exception {
            Path wrapper = dir.resolve("PainSDDfh.xsd");
            Files.writeString(wrapper, wrapperSchema("CustomerDirectDebitInitiationV04"));
            Files.writeString(dir.resolve("iso.xsd"),
                isoSchema(ISO_TYPE.replace("xs:string", "xs:inesistente")));

            var result = service.validate(CUSTOM_NS_DOCUMENT, wrapper);

            assertTrue(result.schemaBroken());
            assertTrue(result.errors().stream().anyMatch(e -> "iso.xsd".equals(e.schemaFile())),
                () -> "errore non attribuito a iso.xsd: " + result.errors());
        }

        @Test
        @DisplayName("un tipo che lo schema importato non definisce rende lo schema non valido")
        void reportsUnknownImportedType(@TempDir Path dir) throws Exception {
            Path wrapper = dir.resolve("PainSDDfh.xsd");
            Files.writeString(wrapper, wrapperSchema("CustomerCreditTransferInitiationV03"));
            Files.writeString(dir.resolve("iso.xsd"), isoSchema(ISO_TYPE));

            var result = service.validate(CUSTOM_NS_DOCUMENT, wrapper);

            assertTrue(result.schemaBroken());
            assertTrue(result.errors().stream().anyMatch(e ->
                    e.fatal() && e.message().contains("CustomerCreditTransferInitiationV03")),
                () -> "errori: " + result.errors());
        }

        @Test
        @DisplayName("un documento non ben formato dà un solo errore, attribuito al documento")
        void reportsMalformedDocumentOnce(@TempDir Path dir) throws Exception {
            var result = service.validate("<nota><testo>x</nota>", writeSchema(dir));

            assertFalse(result.valid());
            assertFalse(result.schemaBroken());
            assertEquals(1, result.errors().size(), () -> "errori: " + result.errors());
            assertTrue(result.errors().get(0).fatal());
            assertTrue(result.errors().get(0).line() > 0);
        }

        @Test
        @DisplayName("la cache dello schema si invalida se il file XSD cambia")
        void schemaCacheInvalidatedOnMainSchemaChange(@TempDir Path dir) throws Exception {
            Path xsd = writeSchema(dir);
            assertTrue(service.validate("<nota><testo>ciao</testo></nota>", xsd).valid());

            Files.writeString(xsd, """
                <?xml version="1.0"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="nota">
                    <xs:complexType>
                      <xs:sequence>
                        <xs:element name="altro" type="xs:string"/>
                      </xs:sequence>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """);
            Files.setLastModifiedTime(xsd, FileTime.fromMillis(System.currentTimeMillis() + 120_000));

            assertFalse(service.validate("<nota><testo>ciao</testo></nota>", xsd).valid(),
                "la cache deve rileggere lo schema modificato");
        }

        @Test
        @DisplayName("la cache si invalida anche se cambia uno schema importato")
        void schemaCacheInvalidatedOnImportedSchemaChange(@TempDir Path dir) throws Exception {
            Path wrapper = dir.resolve("PainSDDfh.xsd");
            Files.writeString(wrapper, wrapperSchema("CustomerDirectDebitInitiationV04"));
            Path iso = dir.resolve("iso.xsd");
            Files.writeString(iso, isoSchema(ISO_TYPE));
            assertTrue(service.validate(CUSTOM_NS_DOCUMENT, wrapper).valid());

            Files.writeString(iso, isoSchema(ISO_TYPE.replace("xs:string", "xs:inesistente")));
            Files.setLastModifiedTime(iso, FileTime.fromMillis(System.currentTimeMillis() + 120_000));

            var result = service.validate(CUSTOM_NS_DOCUMENT, wrapper);
            assertTrue(result.schemaBroken(), "la modifica all’import deve invalidare la cache");
        }

        @Test
        @DisplayName("validate(Path, Path) legge il documento da file in streaming")
        void validatesFromPath(@TempDir Path dir) throws Exception {
            Path xsd = writeSchema(dir);
            Path xml = Files.writeString(dir.resolve("doc.xml"),
                "<nota><testo>ciao</testo></nota>");

            assertTrue(service.validate(xml, xsd).valid());
        }

        @Test
        @DisplayName("un DTD locale valida il documento (stringa e file)")
        void validatesAgainstDtd(@TempDir Path dir) throws Exception {
            Path dtd = Files.writeString(dir.resolve("nota.dtd"), """
                <!ELEMENT nota (testo)>
                <!ELEMENT testo (#PCDATA)>
                <!ATTLIST nota lang CDATA #IMPLIED>
                """);

            assertTrue(service.validate("<nota><testo>x</testo></nota>", dtd).valid());
            var invalid = service.validate("<nota><altro>x</altro></nota>", dtd);
            assertFalse(invalid.valid());
            assertFalse(invalid.schemaBroken(), () -> "errori: " + invalid.errors());

            Path xml = Files.writeString(dir.resolve("doc.xml"), "<nota><testo>x</testo></nota>");
            assertTrue(service.validate(xml, dtd).valid());
        }

        @Test
        @DisplayName("un DTD malformato è riportato come schema rotto")
        void brokenDtdIsSchemaProblem(@TempDir Path dir) throws Exception {
            Path dtd = Files.writeString(dir.resolve("bad.dtd"), "<!ELEMENT nota (testo>");

            var result = service.validate("<nota><testo>x</testo></nota>", dtd);

            assertFalse(result.valid());
            assertTrue(result.schemaBroken(), () -> "errori: " + result.errors());
        }

        @Test
        @DisplayName("RELAX NG in sintassi XML e compatta")
        void validatesRelaxNg(@TempDir Path dir) throws Exception {
            Path rng = Files.writeString(dir.resolve("s.rng"), """
                <grammar xmlns="http://relaxng.org/ns/structure/1.0">
                  <start><element name="root"><element name="a" datatypeLibrary="http://www.w3.org/2001/XMLSchema-datatypes"><data type="string"/></element></element></start>
                </grammar>
                """);
            Path rnc = Files.writeString(dir.resolve("s.rnc"),
                "start = element root { element a { xsd:string } }\n");

            assertTrue(service.validate("<root><a>x</a></root>", rng).valid());
            assertFalse(service.validate("<root><b>x</b></root>", rng).valid());
            assertTrue(service.validate("<root><a>x</a></root>", rnc).valid());
            assertFalse(service.validate("<root/>", rnc).valid());

            Path xml = Files.writeString(dir.resolve("doc.xml"), "<root><a>x</a></root>");
            assertTrue(service.validate(xml, rng).valid());
        }

        @Test
        @DisplayName("una grammatica RELAX NG rotta è riportata come schema rotto")
        void brokenRelaxNgIsSchemaProblem(@TempDir Path dir) throws Exception {
            Path rng = Files.writeString(dir.resolve("bad.rng"), "<grammar><start>");

            var result = service.validate("<root/>", rng);

            assertFalse(result.valid());
            assertTrue(result.schemaBroken(), () -> "errori: " + result.errors());
        }

        @Test
        @DisplayName("un'entità esterna non viene risolta durante la validazione (XXE)")
        void doesNotResolveExternalEntities(@TempDir Path dir) throws Exception {
            Path secret = Files.writeString(dir.resolve("secret.txt"), "SECRET_VALUE");
            Path xsd = dir.resolve("nota.xsd");
            Files.writeString(xsd, """
                <?xml version="1.0"?>
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="nota"><xs:complexType><xs:sequence>
                    <xs:element name="testo"><xs:simpleType><xs:restriction base="xs:string">
                      <xs:pattern value="[0-9]+"/>
                    </xs:restriction></xs:simpleType></xs:element>
                  </xs:sequence></xs:complexType></xs:element>
                </xs:schema>
                """);
            String xml = "<!DOCTYPE nota [<!ENTITY xxe SYSTEM \"" + secret.toUri() + "\">]>"
                + "<nota><testo>&xxe;</testo></nota>";

            var result = service.validate(xml, xsd);

            assertFalse(result.valid());
            assertTrue(result.errors().stream()
                    .noneMatch(e -> e.message() != null && e.message().contains("SECRET_VALUE")),
                () -> "contenuto del file finito negli errori: " + result.errors());
        }

        @Test
        @DisplayName("uno schema importato via http non viene scaricato")
        void doesNotFetchRemoteSchemaImports(@TempDir Path dir) throws Exception {
            StringBuilder request = new StringBuilder();
            Path wrapper = dir.resolve("wrapper.xsd");

            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                int port = server.getLocalPort();
                Thread serverThread = new Thread(() -> {
                    try (Socket socket = server.accept()) {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.ISO_8859_1));
                        String line;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            request.append(line).append('\n');
                        }
                        byte[] body = """
                            <?xml version="1.0"?>
                            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                                       targetNamespace="urn:iso" elementFormDefault="qualified">
                              <xs:complexType name="T"><xs:sequence>
                                <xs:element name="MsgId" type="xs:string"/>
                              </xs:sequence></xs:complexType>
                            </xs:schema>
                            """.getBytes(StandardCharsets.UTF_8);
                        OutputStream out = socket.getOutputStream();
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: "
                            + body.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                        out.write(body);
                        out.flush();
                    } catch (java.io.IOException ignored) {
                        // Attesa interrotta quando nessun client è arrivato: è l'esito atteso.
                    }
                });
                serverThread.setDaemon(true);
                serverThread.start();

                Files.writeString(wrapper, """
                    <?xml version="1.0"?>
                    <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:iso="urn:iso"
                               targetNamespace="urn:wrap" elementFormDefault="qualified">
                      <xs:import namespace="urn:iso" schemaLocation="http://127.0.0.1:%d/iso.xsd"/>
                      <xs:element name="Wrap"><xs:complexType><xs:sequence>
                        <xs:element name="Body" type="iso:T"/>
                      </xs:sequence></xs:complexType></xs:element>
                    </xs:schema>
                    """.formatted(port));

                var result = service.validate(
                    "<Wrap xmlns=\"urn:wrap\" xmlns:iso=\"urn:iso\">"
                        + "<Body><iso:MsgId>x</iso:MsgId></Body></Wrap>", wrapper);

                assertTrue(result.schemaBroken(),
                    () -> "l'import remoto non doveva essere risolto: " + result.errors());
                serverThread.join(1000);
                assertEquals("", request.toString(), "un import http è stato scaricato");
            }
        }
    }
}
