package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Trasformazioni XSLT (stringa e file→file, parametri, cancellazione). */
class XsltServiceTest {
    @Test void xslt30LocalIncludeAndMaps(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("part.xsl"), """
            <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
              <xsl:template match="/"><xsl:value-of select="map{'total':sum(//a)}?total"/></xsl:template>
            </xsl:stylesheet>""");
        var main = Files.writeString(dir.resolve("main.xsl"), """
            <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
              <xsl:include href="part.xsl"/><xsl:output method="text"/>
            </xsl:stylesheet>""");
        assertEquals("5", new XsltService().transform("<r><a>2</a><a>3</a></r>", main, Map.of()));
    }

    @Test void blocksDoctypeAndSecondaryWritesAndPreservesPreviousOutput(@TempDir Path dir) throws Exception {
        Path in = Files.writeString(dir.resolve("in.xml"), "<!DOCTYPE root><root/>");
        Path out = Files.writeString(dir.resolve("out.xml"), "original");
        Path xsl = Files.writeString(dir.resolve("main.xsl"), STYLESHEET);
        var service = new XsltService();
        assertThrows(Exception.class, () -> service.transform(in, xsl, out, Map.of(), () -> false));
        assertEquals("original", Files.readString(out));
        Path other = dir.resolve("secondary.xml");
        Files.writeString(xsl, """
            <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
              <xsl:template match="/"><xsl:result-document href="%s"><secondary/></xsl:result-document></xsl:template>
            </xsl:stylesheet>""".formatted(other.toUri()));
        assertThrows(Exception.class, () -> service.transform("<root/>", xsl, Map.of()));
        assertFalse(Files.exists(other));
    }

    private static final String STYLESHEET = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xsl:stylesheet version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
          <xsl:output method="xml" encoding="UTF-8" indent="yes"/>
          <xsl:param name="label" select="'default'"/>
          <xsl:template match="/root">
            <out><xsl:value-of select="$label"/>:<xsl:value-of select="a"/></out>
          </xsl:template>
        </xsl:stylesheet>
        """;

    @Test
    @DisplayName("trasforma una stringa applicando i parametri")
    void transformsStringWithParameters(@TempDir Path dir) throws Exception {
        Path xsl = Files.writeString(dir.resolve("style.xsl"), STYLESHEET);

        String out = new XsltService().transform("<root><a>x</a></root>", xsl,
            Map.of("label", "Hello"));

        assertTrue(out.contains("<out>Hello:x</out>"), out);
    }

    @Test
    @DisplayName("trasforma da file a file")
    void transformsFileToFile(@TempDir Path dir) throws Exception {
        Path xsl = Files.writeString(dir.resolve("style.xsl"), STYLESHEET);
        Path input = Files.writeString(dir.resolve("in.xml"), "<root><a>y</a></root>");
        Path output = dir.resolve("out.xml");

        new XsltService().transform(input, xsl, output, Map.of("label", "File"), () -> false);

        assertTrue(Files.readString(output, StandardCharsets.UTF_8).contains("File:y"));
    }

    @Test
    @DisplayName("un token già annullato interrompe prima di scrivere output")
    void cancellationBeforeStart(@TempDir Path dir) throws Exception {
        Path xsl = Files.writeString(dir.resolve("style.xsl"), STYLESHEET);
        Path input = Files.writeString(dir.resolve("in.xml"), "<root><a>y</a></root>");
        Path output = dir.resolve("out.xml");

        assertThrows(OperationCancelledException.class,
            () -> new XsltService().transform(input, xsl, output, Map.of(), () -> true));
        assertFalse(Files.exists(output));
    }

    @Test
    @DisplayName("un include http nel foglio viene bloccato")
    void remoteIncludesAreBlocked(@TempDir Path dir) throws Exception {
        Path xsl = Files.writeString(dir.resolve("remote.xsl"), """
            <?xml version="1.0"?>
            <xsl:stylesheet version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
              <xsl:include href="http://127.0.0.1:9/evil.xsl"/>
              <xsl:template match="/"><out/></xsl:template>
            </xsl:stylesheet>
            """);

        assertThrows(Exception.class,
            () -> new XsltService().transform("<root/>", xsl, Map.of()));
    }
}
