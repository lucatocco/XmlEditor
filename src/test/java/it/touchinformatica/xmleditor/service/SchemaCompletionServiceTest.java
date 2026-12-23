package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Suggerimenti di completamento derivati da uno schema XSD. */
class SchemaCompletionServiceTest {

    private static final String SCHEMA = """
        <?xml version="1.0"?>
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:annotation><xs:documentation>Radice di esempio</xs:documentation></xs:annotation>
          <xs:element name="root">
            <xs:complexType>
              <xs:sequence>
                <xs:element name="item" type="ItemType"/>
                <xs:element name="extra" type="xs:string" minOccurs="0"/>
              </xs:sequence>
            </xs:complexType>
          </xs:element>
          <xs:complexType name="ItemType">
            <xs:annotation><xs:documentation>Elemento riga</xs:documentation></xs:annotation>
            <xs:sequence>
              <xs:element name="name" type="xs:string"/>
            </xs:sequence>
            <xs:attribute name="status" use="required">
              <xs:simpleType>
                <xs:restriction base="xs:string">
                  <xs:enumeration value="draft"/>
                  <xs:enumeration value="shipped"/>
                </xs:restriction>
              </xs:simpleType>
            </xs:attribute>
            <xs:attribute name="id" type="xs:string"/>
          </xs:complexType>
        </xs:schema>
        """;

    private final SchemaCompletionService service = new SchemaCompletionService();

    @Test
    @DisplayName("suggerisce i figli attesi e quelli globali per la radice")
    void suggestsChildren(@TempDir Path dir) throws Exception {
        Path xsd = Files.writeString(dir.resolve("main.xsd"), SCHEMA);

        assertEquals(List.of("item", "extra"),
            service.childElementSuggestions(xsd, "root", "").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
        assertTrue(service.childElementSuggestions(xsd, "root", "it").stream()
            .anyMatch(s -> s.text().equals("item")));
        assertEquals(List.of("root"),
            service.childElementSuggestions(xsd, null, "").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
        String detail = service.childElementSuggestions(xsd, "root", "item").get(0).detail();
        assertTrue(detail.contains("Elemento riga"), detail);
    }

    @Test
    @DisplayName("suggerisce gli attributi dichiarati per l’elemento")
    void suggestsAttributes(@TempDir Path dir) throws Exception {
        Path xsd = Files.writeString(dir.resolve("main.xsd"), SCHEMA);

        var attrs = service.attributeSuggestions(xsd, "item", "");

        assertTrue(attrs.stream().anyMatch(s -> s.text().equals("status")), attrs.toString());
        assertTrue(attrs.stream().anyMatch(s -> s.text().equals("id")), attrs.toString());
        assertEquals(1, service.attributeSuggestions(xsd, "item", "st").size());
    }

    @Test
    @DisplayName("suggerisce i valori enumerati di un attributo")
    void suggestsEnumValues(@TempDir Path dir) throws Exception {
        Path xsd = Files.writeString(dir.resolve("main.xsd"), SCHEMA);

        assertEquals(List.of("shipped"),
            service.attributeValueSuggestions(xsd, "item", "status", "sh").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
        assertEquals(2, service.attributeValueSuggestions(xsd, "item", "status", "").size());
        assertTrue(service.attributeValueSuggestions(xsd, "item", "id", "").isEmpty());
    }

    @Test
    @DisplayName("segue gli import locali e invalida la cache se cambiano")
    void followsImportsAndInvalidatesCache(@TempDir Path dir) throws Exception {
        Path iso = Files.writeString(dir.resolve("iso.xsd"), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:iso">
              <xs:complexType name="T">
                <xs:sequence>
                  <xs:element name="MsgId" type="xs:string"/>
                </xs:sequence>
              </xs:complexType>
            </xs:schema>
            """);
        Path main = Files.writeString(dir.resolve("main.xsd"), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                       xmlns:iso="urn:iso" targetNamespace="urn:wrap" elementFormDefault="qualified">
              <xs:import namespace="urn:iso" schemaLocation="iso.xsd"/>
              <xs:element name="Wrap">
                <xs:complexType>
                  <xs:sequence>
                    <xs:element name="Body" type="iso:T"/>
                  </xs:sequence>
                </xs:complexType>
              </xs:element>
            </xs:schema>
            """);

        assertEquals(List.of("Body"),
            service.childElementSuggestions(main, "Wrap", "").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
        assertEquals(List.of("MsgId"),
            service.childElementSuggestions(main, "Body", "").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());

        Files.writeString(iso, """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:iso">
              <xs:complexType name="T">
                <xs:sequence>
                  <xs:element name="Ref" type="xs:string"/>
                </xs:sequence>
              </xs:complexType>
            </xs:schema>
            """);
        Files.setLastModifiedTime(iso, FileTime.fromMillis(System.currentTimeMillis() + 120_000));

        assertEquals(List.of("Ref"),
            service.childElementSuggestions(main, "Body", "").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
    }

    @Test
    @DisplayName("i tag di chiusura partono dall’elemento più interno")
    void closingSuggestionsInnermostFirst() {
        var suggestions = SchemaCompletionService.closingSuggestions(
            List.of("root", "a", "b"), "");

        assertEquals(List.of("b", "a", "root"),
            suggestions.stream().map(SchemaCompletionService.Suggestion::text).toList());
        assertEquals(List.of("b"),
            SchemaCompletionService.closingSuggestions(
                List.of("root", "a", "b"), "b").stream()
                .map(SchemaCompletionService.Suggestion::text).toList());
    }
}
