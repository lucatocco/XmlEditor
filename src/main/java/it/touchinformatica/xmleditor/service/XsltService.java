package it.touchinformatica.xmleditor.service;

import net.sf.saxon.TransformerFactoryImpl;
import javax.xml.transform.*;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Trasformazioni XSLT 3.0 con Saxon-HE. Il foglio e i suoi include sono
 * scelti dall'utente, ma restano confinati ai file locali: DTD esterni
 * disabilitati, stylesheet solo `file:` (niente download durante la
 * trasformazione, niente `document()` verso la rete).
 */
public final class XsltService {

    public String transform(String xml, Path stylesheet, Map<String, String> parameters)
            throws Exception {
        return transform(xml, stylesheet, parameters, () -> false);
    }

    public String transform(String xml, Path stylesheet, Map<String, String> parameters,
                            BooleanSupplier cancelled) throws Exception {
        checkCancelled(cancelled);
        Transformer transformer = newTransformer(stylesheet, parameters);
        StringWriter writer = new StringWriter();
        transformer.transform(new StreamSource(new StringReader(xml)), new StreamResult(writer));
        checkCancelled(cancelled);
        return writer.toString();
    }

    /** Trasformazione da file a file: input e output restano su disco. */
    public void transform(Path xml, Path stylesheet, Path output,
                          Map<String, String> parameters, BooleanSupplier cancelled)
            throws Exception {
        Objects.requireNonNull(xml, "xml");
        Objects.requireNonNull(stylesheet, "stylesheet");
        Objects.requireNonNull(output, "output");
        checkCancelled(cancelled);

        Transformer transformer = newTransformer(stylesheet, parameters);
        transformer.setOutputProperty(OutputKeys.ENCODING, StandardCharsets.UTF_8.name());

        Path parent = output.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, ".xslt-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                transformer.transform(new StreamSource(xml.toFile()), new StreamResult(out));
            }
            checkCancelled(cancelled);
            Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private Transformer newTransformer(Path stylesheet, Map<String, String> parameters)
            throws Exception {
        var config = SaxonEngine.create().getUnderlyingConfiguration();
        config.setResourceResolver(SaxonEngine.localFiles(stylesheet));
        TransformerFactory factory = new TransformerFactoryImpl(config);
        ErrorListener listener = new ErrorListener() {
            @Override public void warning(TransformerException e) {}
            @Override public void error(TransformerException e) throws TransformerException { throw e; }
            @Override public void fatalError(TransformerException e) throws TransformerException {
                throw e;
            }
        };
        factory.setErrorListener(listener);

        Transformer transformer = factory.newTransformer(new StreamSource(stylesheet.toRealPath().toFile()));
        transformer.setErrorListener(listener);
        if (parameters != null) {
            parameters.forEach(transformer::setParameter);
        }
        return transformer;
    }

    private static void checkCancelled(BooleanSupplier cancelled)
            throws OperationCancelledException {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new OperationCancelledException();
        }
    }
}
