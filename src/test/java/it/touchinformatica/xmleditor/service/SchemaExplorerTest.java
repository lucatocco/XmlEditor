package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SchemaExplorerTest {
    @TempDir Path dir;
    private static final String SCHEMA = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' ";

    @Test void linksAcrossNamespacesAndCyclesWithUnsavedEdits() throws Exception {
        var path = Files.writeString(dir.resolve("main.xsd"), "<old/>");
        Files.writeString(dir.resolve("types.xsd"), SCHEMA + """
            targetNamespace='urn:types'>
              <xs:import namespace='urn:main' schemaLocation='main.xsd'/>
              <xs:simpleType name='Code'><xs:restriction base='xs:string'>
                <xs:enumeration value='AB'/>
              </xs:restriction></xs:simpleType>
            </xs:schema>""");
        var model = new SchemaExplorer(path, SCHEMA + """
            targetNamespace='urn:main' xmlns:t='urn:types'>
              <xs:import namespace='urn:types' schemaLocation='types.xsd'/>
              <xs:complexType name='Code'/>
              <xs:element name='item' type='t:Code'/>
            </xs:schema>""");
        assertEquals(2, model.roots().size());
        var root = model.roots().getFirst();
        var imported = model.roots().getLast();
        assertSame(root, model.links(imported.children().getFirst()).get("main.xsd"));
        var target = model.links(root.children().getLast()).get("type → t:Code");
        assertSame(imported.children().getLast(), target);
        assertTrue(target.children().getFirst().children().getFirst().details().contains("value = AB"));
        assertTrue(model.unavailable().isEmpty());
    }

    @Test void includedGroupsAndRecursiveTypesAreLinksNotCopies() throws Exception {
        Path main = Files.writeString(dir.resolve("a.xsd"), SCHEMA + """
            targetNamespace='urn:test' xmlns:t='urn:test'>
            <xs:include schemaLocation='other%20file.xsd'/>
            <xs:complexType name='Tree'><xs:group ref='t:branches'/></xs:complexType></xs:schema>""");
        Files.writeString(dir.resolve("other file.xsd"), SCHEMA + """
            ><xs:group name='branches'><xs:sequence>
              <xs:element name='child' type='Tree' minOccurs='0' maxOccurs='unbounded'/>
            </xs:sequence></xs:group></xs:schema>""");
        var model = new SchemaExplorer(main, null);
        var type = model.roots().getFirst().children().getLast();
        var group = model.links(type.children().getFirst()).get("ref → t:branches");
        var child = group.children().getFirst().children().getFirst();
        assertTrue(child.toString().contains("[0..unbounded]"));
        assertSame(type, model.links(child).get("type → Tree"));
    }

    @Test void rejectsDtdAndReportsUnavailableImportsWithoutLeavingDirectory() throws Exception {
        var folder = Files.createDirectory(dir.resolve("schemas"));
        Files.writeString(dir.resolve("outside.xsd"), SCHEMA + "/>");
        var main = Files.writeString(folder.resolve("main.xsd"), SCHEMA + """
            ><xs:include schemaLocation='../outside.xsd'/>
            <xs:include schemaLocation='https://example.invalid/x.xsd'/>
            <xs:include schemaLocation='bad.xsd'/></xs:schema>""");
        Files.writeString(folder.resolve("bad.xsd"), "<bad/>");
        var model = new SchemaExplorer(main, null);
        assertEquals(1, model.roots().size());
        assertEquals(3, model.unavailable().size());
        assertThrows(SAXException.class, () -> new SchemaExplorer(main, "<!DOCTYPE schema>" + SCHEMA + "/>"));
        assertThrows(IOException.class, () -> new SchemaExplorer(main, "<schema/>"));
    }

    @Test void adviceIncludesRealValidatorParametersAndOriginalDiagnostic() throws Exception {
        var file = Files.writeString(dir.resolve("values.xsd"), SCHEMA + """
            ><xs:element name='order'><xs:complexType>
              <xs:sequence><xs:element name='price' type='xs:decimal'/></xs:sequence>
              <xs:attribute name='code' use='required'/>
            </xs:complexType></xs:element></xs:schema>""");
        var service = new XmlService();
        var result = service.validate("<order/>", file);
        assertFalse(result.schemaBroken());
        List<String> hints = result.errors().stream().map(err -> {
            String summary = ValidationAdvice.summary(err.message());
            assertNotEquals(err.message(), summary);
            assertTrue(ValidationAdvice.details(err.message()).endsWith(err.message()));
            return summary;
        }).toList();
        assertTrue(hints.stream().anyMatch(s -> s.contains("code")), hints.toString());
        assertTrue(hints.stream().anyMatch(s -> s.contains("price")), hints.toString());
        assertTrue(service.validate("<order code='ok'><price>bad</price></order>", file).errors().stream()
            .anyMatch(e -> ValidationAdvice.summary(e.message()).contains("12.50")));
    }

    @Test void handlesLocalizedDiagnosticsAndLeavesUnknownCodesAlone() {
        assertTrue(ValidationAdvice.summary("cvc-complex-type.4: l'attributo 'ID' deve apparire sull'elemento \"r\".")
            .endsWith("'ID'"));
        assertTrue(ValidationAdvice.summary("cvc-enumeration-valid : La valeur 'C' … '[A, B]'.").endsWith("[A, B]"));
        assertEquals("Unknown: abc", ValidationAdvice.details("Unknown: abc"));
    }
}
