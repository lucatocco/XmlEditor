package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class SchematronServiceTest {
    @TempDir Path dir;
    private final XmlService service = new XmlService();
    private static final String SCHEMA = """
        <schema xmlns="http://purl.oclc.org/dsdl/schematron" queryBinding="xslt3">
          <ns prefix="p" uri="urn:products"/>
          <pattern><rule context="p:product">
            <let name="price" value="map{'amount':number(@price)}?amount"/>
            <assert test="$price gt 0">Price: <value-of select="@price"/></assert>
            <report test="not(@id)">Missing code</report>
          </rule></pattern>
        </schema>""";

    @Test void namespaceLineNumbersAndSeverity() throws Exception {
        Path schema = Files.writeString(dir.resolve("prices.sch"), SCHEMA);
        var bad = service.validate("<r xmlns='urn:products'>\n<product price='1' id='a'/>\n<product price='-2'/></r>", schema);
        assertFalse(bad.schemaBroken(), bad.toString());
        assertFalse(bad.valid());
        assertEquals(2, bad.errors().size(), bad.toString());
        var first = bad.errors().getFirst();
        assertEquals(3, first.line());
        assertTrue(first.message().contains("-2"));
        assertEquals(XmlService.Severity.ERROR, first.severity());
        var warning = service.validate("<product xmlns='urn:products' price='1'/>", schema);
        assertTrue(warning.valid(), warning.toString());
        assertEquals(XmlService.Severity.WARNING, warning.errors().getFirst().severity());
        assertTrue(service.validate("<product xmlns='urn:products' price='1' id='ok'/>", schema).errors().isEmpty());
        Files.writeString(schema, SCHEMA.replace("gt 0", "gt 9"));
        assertFalse(service.validate("<product xmlns='urn:products' price='1' id='ok'/>", schema).valid());
    }

    @Test void distinguishesInvalidXmlAndInvalidRules() throws Exception {
        Path schema = Files.writeString(dir.resolve("prices.sch"), SCHEMA);
        var malformed = service.validate("<bad>", schema);
        assertFalse(malformed.valid());
        assertFalse(malformed.schemaBroken());
        assertFalse(service.validate("<!DOCTYPE r><r/>", schema).valid());
        Files.writeString(schema, SCHEMA.replace("$price gt 0", "1 + "));
        assertTrue(service.validate("<r/>", schema).schemaBroken());
        Files.writeString(schema, "<schema/>");
        assertTrue(service.validate("<r/>", schema).schemaBroken());
    }

    @Test void localIncludeIsRefreshedAndExternalIncludesAreBlocked() throws Exception {
        String header = "xmlns='http://purl.oclc.org/dsdl/schematron'";
        String main = "<schema " + header + "><include href='part.sch'/></schema>";
        Path schema = Files.writeString(dir.resolve("main.sch"), main);
        Path part = Files.writeString(dir.resolve("part.sch"), "<pattern " + header + "><rule context='r'>"
            + "<assert test='@code'>code</assert></rule></pattern>");
        var first = service.validate("<r/>", schema);
        assertFalse(first.valid());
        assertFalse(first.schemaBroken(), first.toString());
        Files.writeString(part, Files.readString(part).replace("@code", "true()"));
        assertTrue(service.validate("<r/>", schema).valid());
        Files.writeString(schema, main.replace("part.sch", "https://example.invalid/part.sch"));
        assertTrue(service.validate("<r/>", schema).schemaBroken());
    }
}
