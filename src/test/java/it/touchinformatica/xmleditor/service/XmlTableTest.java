package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.SAXException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assertions.*;

class XmlTableTest {
    private static final String XML = """
        <?xml version="1.0"?>
        <?test flag="a"?>
        <r xmlns:p="urn:products">
          <!-- <p:item/> -->
          <p:item id = '001'><info><title><![CDATA[A<B]]></title></info><price>10</price><x/><x>y</x></p:item>
          <p:item id = "002" note="x > y"><info><title>B &amp; C</title></info><price>2</price></p:item>
        </r>
        """;

    @Test void sortedFilteredEditsKeepSourceIdentityAndLexicalForm() throws Exception {
        var model = new XmlTable(XML);
        var sheet = model.sheet(model.groups().getFirst());
        assertEquals("/r/p:item", model.groups().getFirst().path());
        assertTrue(sheet.columns().containsAll(List.of("@id", "@note", "info/title", "price", "x", "x[2]")));
        var rows = new ArrayList<>(sheet.rows());
        rows.sort((a,b) -> XmlTable.compare(a.value("price"), b.value("price")));
        assertEquals("002", rows.getFirst().value("@id"));
        assertTrue(rows.getFirst().matches("info/title", "b & c"));
        assertFalse(rows.getFirst().matches("price", "b"));
        assertNull(rows.getLast().cells().get("@note"));
        rows.getFirst().cells().get("@note").set("xyz \" \t &");
        rows.getLast().cells().get("@id").set("O'Neil");
        rows.getLast().cells().get("x").set("<&>");
        rows.getFirst().cells().get("price").set("20");
        assertEquals(XML.replace("x > y", "xyz &quot; &#9; &amp;").replace("001", "O&apos;Neil")
            .replace("<x/>", "<x>&lt;&amp;&gt;</x>").replace(">2<", ">20<"), model.apply());
    }

    @Test void changesAreSharedAcrossPathsAndCanBeReverted() throws Exception {
        var model = new XmlTable(XML);
        var path = model.groups().stream().filter(g -> g.path().endsWith("/title")).findFirst().orElseThrow();
        var cell = model.sheet(path).rows().getFirst().cells().get("#text");
        cell.set("A]]>B");
        assertEquals("A]]>B", model.sheet(model.groups().getFirst()).rows().getFirst().value("info/title"));
        assertEquals(1, model.changeCount());
        assertTrue(model.apply().contains("<![CDATA[A]]]]><![CDATA[>B]]>"));
        cell.set("A<B");
        assertEquals(0, model.changeCount());
        assertEquals(XML, model.apply());
    }

    @Test void protectsMarkupAndRejectsBadXml() throws Exception {
        var model = new XmlTable("<a><b>text<!--note-->more</b><c>ok</c></a>");
        var row = model.sheet(model.groups().getFirst()).rows().getFirst();
        assertFalse(row.cells().get("b").editable());
        assertThrows(IllegalArgumentException.class, () -> row.cells().get("c").set("\u0000"));
        assertThrows(SAXException.class, () -> new XmlTable("<!DOCTYPE a><a/>"));
        assertThrows(SAXException.class, () -> new XmlTable("<a><b></a>"));
    }

    @Test void exportsOnlyVisibleRowsAsLiteralText(@TempDir Path temp) throws Exception {
        var model = new XmlTable(XML);
        var row = model.sheet(model.groups().getFirst()).rows().getLast();
        row.cells().get("price").set("=1+2");
        var columns = List.of("price", "@id", "info/title");
        var csv = temp.resolve("test.csv");
        TableExport.save(csv, columns, List.of(row));
        assertEquals("\ufeff\"price\";\"@id\";\"info/title\"\r\n\"'=1+2\";\"002\";\"B & C\"\r\n", Files.readString(csv));
        var xlsx = temp.resolve("test.xlsx");
        TableExport.save(xlsx, columns, List.of(row));
        try (ZipFile zip = new ZipFile(xlsx.toFile())) {
            var sheet = new String(zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(sheet.contains("=1+2"));
            assertFalse(sheet.contains("<f>"));
            assertTrue(sheet.contains("002"));
            assertFalse(sheet.contains("001<"));
            assertTrue(sheet.contains("A1:C2"));
        }
    }
}
