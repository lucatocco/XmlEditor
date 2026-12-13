package it.touchinformatica.xmleditor.util;

import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

/**
 * Configurazione anti-XXE per i parser che leggono XML fornito dall'utente.
 *
 * <p>{@link XMLConstants#FEATURE_SECURE_PROCESSING} da solo non vieta alle entità
 * esterne di leggere file locali: qui si disattivano esplicitamente entità e DTD
 * esterni. Il DOCTYPE resta ammesso, così i documenti con entità dichiarate al
 * loro interno continuano a funzionare; a essere bloccato è solo l'accesso a
 * risorse fuori dal documento.</p>
 */
public final class SecureXmlParsing {

    /** Proprietà JAXP del limite di profondità degli elementi. */
    public static final String JAXP_MAX_ELEMENT_DEPTH =
        "http://www.oracle.com/xml/jaxp/properties/maxElementDepth";

    /**
     * Il default JDK con secure processing è 100: documenti validi annidati
     * oltre vengono rifiutati come “malformati”. 1000 resta un tetto prudente
     * per parser che lavorano su stack heap/array, non su ricorsione Java.
     */
    public static final int MAX_ELEMENT_DEPTH = 1000;

    private SecureXmlParsing() {}

    public static void harden(DocumentBuilderFactory factory) throws ParserConfigurationException {
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try {
            factory.setAttribute(JAXP_MAX_ELEMENT_DEPTH, MAX_ELEMENT_DEPTH);
        } catch (IllegalArgumentException ignored) {
            // Provider senza questa proprietà: resta il default JDK.
        }
    }

    /**
     * Crea un SAX parser già configurato. Le proprietà JAXP di accesso esterno
     * vanno impostate sul parser, non sulla factory.
     */
    public static SAXParser newSecureSAXParser() throws ParserConfigurationException, SAXException {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);

        SAXParser parser = factory.newSAXParser();
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try {
            parser.setProperty(JAXP_MAX_ELEMENT_DEPTH, MAX_ELEMENT_DEPTH);
        } catch (SAXException ignored) {
            // Provider senza questa proprietà: resta il default JDK.
        }
        return parser;
    }
}
