package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Conversioni XML <-> JSON e XML -> CSV. */
class XmlConversionServiceTest {

    private final XmlConversionService conversions = new XmlConversionService();

    @Test
    @DisplayName("XML in JSON: attributi con @, ripetizioni come array")
    void xmlToJson() throws Exception {
        String json = conversions.xmlToJson("<r id=\"1\"><a>x</a><a>y</a></r>");

        assertTrue(json.contains("\"@id\": \"1\""), json);
        assertTrue(json.contains("\"a\": ["), json);
        assertTrue(json.contains("\"x\"") && json.contains("\"y\""), json);
    }

    @Test
    @DisplayName("JSON in XML con la stessa convenzione")
    void jsonToXml() {
        String xml = conversions.jsonToXml(
            "{\"root\":{\"@id\":\"1\",\"a\":[\"x\",\"y\"],\"b\":{\"@k\":\"v\"}}}");

        assertTrue(xml.contains("<root id=\"1\">"), xml);
        assertEquals(2, xml.split("<a>").length - 1, xml);
        assertTrue(xml.contains("<b k=\"v\"/>") || xml.contains("<b k=\"v\"></b>"), xml);
    }

    @Test
    @DisplayName("JSON non valido viene rifiutato")
    void rejectsInvalidJson() {
        assertThrows(IllegalArgumentException.class, () -> conversions.jsonToXml("{oops"));
    }

    @Test
    @DisplayName("CSV in XML: intestazioni, virgolette e campi vuoti")
    void csvToXml() {
        String csv = "name,first name,name\n"
            + "\"Alpha, A\",\"say \"\"hi\"\"\",x\n"
            + "Beta,,\n";

        String xml = conversions.csvToXml(csv, "data", "record");

        assertTrue(xml.contains("<data>") && xml.contains("<record>"), xml);
        assertTrue(xml.contains("<name>Alpha, A</name>"), xml);
        assertTrue(xml.contains("<first_name>say \"hi\"</first_name>"), xml);
        assertTrue(xml.contains("<name_2>x</name_2>"), xml);
        assertTrue(xml.contains("<first_name/>"), xml);
    }

    @Test
    @DisplayName("CSV con virgolette non chiuse viene rifiutato")
    void rejectsUnterminatedCsvQuote() {
        assertThrows(IllegalArgumentException.class,
            () -> conversions.csvToXml("a,b\n\"unclosed,2"));
    }

    @Test
    @DisplayName("XML di righe in CSV con intestazione dai percorsi")
    void xmlToCsv() throws Exception {
        String csv = conversions.xmlToCsv(
            "<rows><row id=\"1\"><name>Alpha</name><qty>2</qty></row>"
                + "<row id=\"2\"><name>Beta, Jr</name><qty>3</qty></row></rows>");

        String[] lines = csv.split("\n");
        assertTrue(lines[0].contains("row@id") && lines[0].contains("row/name"), lines[0]);
        assertTrue(lines[1].contains("Alpha"), lines[1]);
        assertTrue(lines[2].contains("\"Beta, Jr\""), lines[2]);
    }
}
