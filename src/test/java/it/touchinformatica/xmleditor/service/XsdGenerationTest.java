package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Generazione di un esempio da XSD e inferenza di uno XSD da un documento. */
class XsdGenerationTest {

    private final XmlService xml = new XmlService();

    @Test
    @DisplayName("l'esempio generato da uno schema risulta valido contro lo schema")
    void sampleValidatesAgainstSchema(@TempDir Path dir) throws Exception {
        Path xsd = dir.resolve("nota.xsd");
        Files.writeString(xsd, """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <xs:element name="nota">
                <xs:complexType>
                  <xs:sequence>
                    <xs:element name="testo" type="xs:string"/>
                    <xs:element name="quantita" type="xs:integer" minOccurs="0"/>
                  </xs:sequence>
                  <xs:attribute name="id" type="xs:string" use="required"/>
                </xs:complexType>
              </xs:element>
            </xs:schema>
            """);

        String sample = new XsdSampleGenerator().generate(xsd);

        assertTrue(sample.contains("<nota"), sample);
        assertTrue(xml.validate(sample, xsd).valid(),
            () -> "esempio non valido: " + xml.validate(sample, xsd).errors());
    }

    @Test
    @DisplayName("lo schema inferito valida il documento da cui è stato dedotto")
    void inferredSchemaValidatesSource(@TempDir Path dir) throws Exception {
        String doc = "<root lang=\"it\"><item>10</item><item>20</item><name>Alpha</name></root>";

        String inferred = new XsdInferenceService().infer(doc);
        Path xsd = Files.writeString(dir.resolve("inferred.xsd"), inferred);

        assertTrue(inferred.contains("maxOccurs=\"unbounded\""), inferred);
        assertTrue(inferred.contains("xs:integer"), inferred);
        assertTrue(xml.validate(doc, xsd).valid(),
            () -> "documento non valido contro lo schema inferito: " + xml.validate(doc, xsd).errors());
    }
}
