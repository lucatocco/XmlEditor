package it.touchinformatica.xmleditor.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import it.touchinformatica.xmleditor.testsupport.LocalHttpServer;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Comandi headless: codici di uscita e output principali. */
class CliRunnerTest {

    private record Run(int code, String out, String err) {}

    @Test void batchSchematronWithExplicitSchema(@TempDir Path dir) throws Exception {
        var schema = Files.writeString(dir.resolve("rules.sch"), """
            <schema xmlns="http://purl.oclc.org/dsdl/schematron">
              <pattern><rule context="item"><assert test="@id">Missing ID</assert></rule></pattern>
            </schema>""");
        Files.writeString(dir.resolve("ok.xml"), "<item id='1'/>");
        Files.writeString(dir.resolve("bad.xml"), "<item/>");
        Run run = run("batch-validate", "--schema", schema.toString(), dir.toString());
        assertEquals(1, run.code(), run.err());
        assertTrue(run.out().contains("Missing ID"), run.out());
        assertTrue(run.out().lines().anyMatch(s -> s.startsWith("VALID") && s.contains("ok.xml")), run.out());
    }

    private Run run(String... args) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        int code = CliRunner.run(args, out, err);
        out.flush();
        err.flush();
        return new Run(code, outBytes.toString(StandardCharsets.UTF_8),
            errBytes.toString(StandardCharsets.UTF_8));
    }

    private static Path writeSchema(Path dir) throws Exception {
        return Files.writeString(dir.resolve("nota.xsd"), """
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
    }

    @Test
    @DisplayName("--version e --help escono con 0")
    void versionAndHelp() {
        var version = run("--version");
        assertEquals(0, version.code());
        assertTrue(version.out().contains("XML Editor"), version.out());
        assertEquals(0, run("--help").code());
        assertTrue(run("--help").out().contains("validate"), run("--help").out());
    }

    @Test
    @DisplayName("validate con schema esplicito: 0 se valido, 1 se non valido")
    void validateWithSchema(@TempDir Path dir) throws Exception {
        Path xsd = writeSchema(dir);
        Path ok = Files.writeString(dir.resolve("ok.xml"), "<nota><testo>x</testo></nota>");
        Path ko = Files.writeString(dir.resolve("ko.xml"), "<nota><altro>x</altro></nota>");

        assertEquals(0, run("validate", "--schema", xsd.toString(), ok.toString()).code());
        var invalid = run("validate", "--schema", xsd.toString(), ko.toString());
        assertEquals(1, invalid.code());
        assertTrue(invalid.out().contains("INVALID"), invalid.out());
    }

    @Test
    @DisplayName("format stampa su stdout e --in-place riscrive il file")
    void formatStdoutAndInPlace(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("a.xml"), "<root><a>1</a></root>");

        var stdout = run("format", file.toString());
        assertEquals(0, stdout.code());
        assertTrue(stdout.out().contains("\n    <a>1</a>"), stdout.out());
        assertEquals("<root><a>1</a></root>", Files.readString(file));

        assertEquals(0, run("format", "--in-place", file.toString()).code());
        assertTrue(Files.readString(file).contains("\n    <a>1</a>"));
    }

    @Test
    @DisplayName("batch-validate riassumo e codice di uscita")
    void batchValidate(@TempDir Path dir) throws Exception {
        Path xsdDir = Files.createDirectories(dir.resolve("xsd"));
        Files.writeString(xsdDir.resolve("nota.xsd"),
            Files.readString(writeSchema(dir)));
        Path docs = Files.createDirectories(dir.resolve("docs"));
        Files.writeString(docs.resolve("ok.xml"), "<nota><testo>x</testo></nota>");
        Files.writeString(docs.resolve("ko.xml"), "<nota><altro>x</altro></nota>");

        var result = run("batch-validate", "--xsd-folder", xsdDir.toString(), docs.toString());

        assertEquals(1, result.code());
        assertTrue(result.out().contains("files=2"), result.out());
        assertTrue(result.out().contains("valid=1"), result.out());
        assertTrue(result.out().contains("invalid=1"), result.out());
    }

    @Test
    @DisplayName("diff: 0 se uguali, 1 se diversi")
    void diffExitCodes(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a.xml"), "<r><a>1</a></r>");
        Path same = Files.writeString(dir.resolve("same.xml"), "<r>\n  <a>1</a>\n</r>");
        Path different = Files.writeString(dir.resolve("diff.xml"), "<r><a>2</a></r>");

        assertEquals(0, run("diff", a.toString(), same.toString()).code());
        var changed = run("diff", a.toString(), different.toString());
        assertEquals(1, changed.code());
        assertTrue(changed.out().contains("TEXT_CHANGED"), changed.out());
    }

    @Test
    @DisplayName("xslt da CLI con parametro")
    void xsltFromCli(@TempDir Path dir) throws Exception {
        Path xsl = Files.writeString(dir.resolve("s.xsl"), """
            <?xml version="1.0"?>
            <xsl:stylesheet version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
              <xsl:output method="xml" encoding="UTF-8"/>
              <xsl:param name="label" select="'x'"/>
              <xsl:template match="/root"><out><xsl:value-of select="$label"/></out></xsl:template>
            </xsl:stylesheet>
            """);
        Path xml = Files.writeString(dir.resolve("in.xml"), "<root/>");

        var result = run("xslt", "--stylesheet", xsl.toString(),
            "--param", "label=Hello", xml.toString());

        assertEquals(0, result.code(), result.err());
        assertTrue(result.out().contains("<out>Hello</out>"), result.out());
    }

    @Test
    @DisplayName("validate accetta --schema come URL http(s)")
    void validateWithRemoteSchemaUrl(@TempDir Path dir) throws Exception {
        String schema = Files.readString(writeSchema(dir));
        LocalHttpServer server = new LocalHttpServer(Map.of("/nota.xsd", schema));
        String previous = System.getProperty("xmleditor.remoteSchemaCache");
        System.setProperty("xmleditor.remoteSchemaCache", dir.resolve("cache").toString());
        try {
            Path ok = Files.writeString(dir.resolve("ok.xml"), "<nota><testo>x</testo></nota>");
            String url = server.url("/nota.xsd");

            var result = run("validate", "--schema", url, ok.toString());

            assertEquals(0, result.code(), result.err() + result.out());
            assertTrue(result.out().contains("VALID"), result.out());
        } finally {
            server.close();
            if (previous == null) System.clearProperty("xmleditor.remoteSchemaCache");
            else System.setProperty("xmleditor.remoteSchemaCache", previous);
        }
    }

    @Test
    @DisplayName("comando sconosciuto o opzione ignota: codice 2")
    void usageErrors() {
        assertEquals(2, run("frobnicate").code());
        assertEquals(2, run("validate", "--bogus", "x.xml").code());
        assertEquals(2, run("validate").code());
    }
}
