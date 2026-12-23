package it.touchinformatica.xmleditor.service;

import javax.xml.XMLConstants;
import javax.xml.stream.*;
import java.io.*;
import java.nio.file.*;
import java.util.Properties;

/** Legge solo la radice. Il namespace non è mai usato come indirizzo. */
public final class SchemaCatalog {
    private SchemaCatalog() {}
    private static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    private static final String INVOICE_NS = "http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/";
    private static final String OFFICIAL = "https://www.fatturapa.gov.it/export/documenti/fatturapa/v1.5/";

    static String invoiceSchema(String ns, String root, String version) {
        if ((INVOICE_NS + "v1.2").equals(ns) && "FatturaElettronica".equals(root)
                && ("FPA12".equals(version) || "FPR12".equals(version)))
            return OFFICIAL + "Schema_V" + version + "_v1.2.4.xsd";
        if ((INVOICE_NS + "v1.0").equals(ns) && "FatturaElettronicaSemplificata".equals(root)
                && "FSM10".equals(version))
            return OFFICIAL + "Schema_VFSM10_v1.0.3.xsd";
        return null;
    }

    public static String lookup(String xml) {
        if (xml == null || xml.isBlank()) return null;
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            var reader = factory.createXMLStreamReader(new StringReader(xml.substring(0, Math.min(65536, xml.length()))));
            try {
                if (reader.nextTag() != XMLStreamConstants.START_ELEMENT) return null;
                String ns = reader.getNamespaceURI();
                if (ns == null) return reader.getAttributeValue(XSI, "noNamespaceSchemaLocation");
                String version = reader.getAttributeValue(null, "versione");
                Path catalog = Path.of(System.getProperty("user.home"), ".xmleditor", "catalog.xml");
                if (Files.isRegularFile(catalog)) {
                    var entries = new Properties();
                    try (var input = Files.newInputStream(catalog)) { entries.loadFromXML(input); }
                    String custom = entries.getProperty(ns + "|" + version, entries.getProperty(ns));
                    if (custom != null) return custom;
                }
                String official = invoiceSchema(ns, reader.getLocalName(), version);
                if (official != null) return official;
                String pairs = reader.getAttributeValue(XSI, "schemaLocation");
                if (pairs != null) {
                    String[] tokens = pairs.trim().split("\\s+");
                    for (int i = 0; i + 1 < tokens.length; i += 2)
                        if (ns.equals(tokens[i])) return tokens[i + 1];
                }
            } finally { reader.close(); }
        } catch (XMLStreamException | IOException ignored) {
            // Nessun suggerimento in caso di testata o catalogo illeggibile.
        }
        return null;
    }
}
