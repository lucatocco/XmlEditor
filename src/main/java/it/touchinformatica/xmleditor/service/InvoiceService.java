package it.touchinformatica.xmleditor.service;

import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import javax.xml.stream.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Estrazione locale: non verifica né rigenera firme digitali. */
public final class InvoiceService {
    private InvoiceService() {}
    private static final int MAX_BYTES = 50 * 1024 * 1024;

    public static boolean isEnvelope(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".p7m");
    }

    public static InputStream openXml(Path path) throws IOException {
        return isEnvelope(path) ? new ByteArrayInputStream(extractXml(path)) : Files.newInputStream(path);
    }

    public static String officialSchema(Path path) throws IOException {
        try (var in = openXml(path)) {
            var reader = parser().createXMLStreamReader(in);
            try {
                if (reader.nextTag() != XMLStreamConstants.START_ELEMENT) return null;
                return SchemaCatalog.invoiceSchema(reader.getNamespaceURI(), reader.getLocalName(),
                    reader.getAttributeValue(null, "versione"));
            } finally { reader.close(); }
        } catch (XMLStreamException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    public static byte[] extractXml(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) throw new IOException("P7M > 50 MiB");
        try (var in = Files.newInputStream(path)) {
            byte[] data = in.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("P7M > 50 MiB");
            if (data.length > 0 && data[0] != 0x30)
                data = Base64.getMimeDecoder().decode(data);
            var signed = new CMSSignedData(data).getSignedContent();
            if (signed == null || !(signed.getContent() instanceof byte[] xml))
                throw new IOException("P7M: missing embedded XML");
            var reader = parser().createXMLStreamReader(new ByteArrayInputStream(xml));
            try {
                if (reader.nextTag() != XMLStreamConstants.START_ELEMENT)
                    throw new IOException("P7M: expected XML");
            } finally { reader.close(); }
            return xml;
        } catch (CMSException | XMLStreamException | RuntimeException e) {
            throw new IOException("P7M: " + e.getMessage(), e);
        }
    }

    private static XMLInputFactory parser() {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    public record Attachment(String name, byte[] bytes) {
        @Override public String toString() { return name + " (" + bytes.length + " B)"; }
    }

    public static List<Attachment> attachments(String xml) throws IOException {
        List<Attachment> result = new ArrayList<>();
        if (xml.length() > MAX_BYTES) throw new IOException("XML > 50 MiB");
        try {
            var r = parser().createXMLStreamReader(new StringReader(xml));
            try {
                if (r.nextTag() != XMLStreamConstants.START_ELEMENT ||
                        SchemaCatalog.invoiceSchema(r.getNamespaceURI(), r.getLocalName(),
                            r.getAttributeValue(null, "versione")) == null) return List.of();
                int depth = 1;
                boolean body = false, inside = false;
                String name = null, payload = null;
                while (r.hasNext()) {
                    int event = r.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        depth++;
                        String tag = r.getLocalName();
                        if (depth == 2) body = "FatturaElettronicaBody".equals(tag);
                        if (depth == 3 && body && "Allegati".equals(tag)) {
                            inside = true;
                            name = payload = null;
                        }
                        if (inside && depth == 4 && ("NomeAttachment".equals(tag) || "Attachment".equals(tag))) {
                            if ("NomeAttachment".equals(tag)) name = r.getElementText().trim();
                            else payload = r.getElementText();
                            depth--;
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        if (inside && depth == 3) {
                            inside = false;
                            if (payload == null || name == null || name.isBlank())
                                throw new IOException("Missing NomeAttachment / Attachment");
                            if (result.size() >= 500) throw new IOException("Allegati > 500");
                            String safe = name.replaceAll("[^\\p{L}\\p{N}._ -]", "_")
                                .replaceFirst("^[. ]+", "_");
                            result.add(new Attachment(safe, Base64.getDecoder().decode(payload.replaceAll("\\s+", ""))));
                        }
                        depth--;
                    }
                }
            } finally { r.close(); }
        } catch (XMLStreamException | IllegalArgumentException e) {
            throw new IOException("Allegati: " + e.getMessage(), e);
        }
        return result;
    }
}
