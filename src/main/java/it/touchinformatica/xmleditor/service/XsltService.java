package it.touchinformatica.xmleditor.service;

import javax.xml.XMLConstants;
import javax.xml.transform.*;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Trasformazioni XSLT con il motore JDK. Il foglio e i suoi include sono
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

        boolean completed = false;
        try {
            if (output.getParent() != null) Files.createDirectories(output.getParent());
            try (OutputStream out = Files.newOutputStream(output)) {
                transformer.transform(new StreamSource(xml.toFile()), new StreamResult(out));
            }
            completed = true;
        } catch (Exception e) {
            if (!completed) {
                try { Files.deleteIfExists(output); } catch (IOException ignored) { }
            }
            throw e;
        }
        checkCancelled(cancelled);
    }

    private Transformer newTransformer(Path stylesheet, Map<String, String> parameters)
            throws Exception {
        TransformerFactory factory = TransformerFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        try {
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        } catch (IllegalArgumentException ignored) { }
        try {
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "file");
        } catch (IllegalArgumentException ignored) { }
        factory.setURIResolver(localFileResolver());

        List<String> errors = new ArrayList<>();
        ErrorListener listener = new ErrorListener() {
            @Override public void warning(TransformerException e) {
                errors.add(String.valueOf(e.getMessage()));
            }
            @Override public void error(TransformerException e) {
                errors.add(String.valueOf(e.getMessage()));
            }
            @Override public void fatalError(TransformerException e) throws TransformerException {
                throw e;
            }
        };
        factory.setErrorListener(listener);

        Transformer transformer = factory.newTransformer(new StreamSource(stylesheet.toFile()));
        transformer.setErrorListener(listener);
        if (parameters != null) {
            parameters.forEach(transformer::setParameter);
        }
        if (!errors.isEmpty()) {
            throw new TransformerException(errors.get(0));
        }
        return transformer;
    }

    /** Solo URI `file:` (assoluti o relativi alla base): niente rete da XSLT. */
    private static URIResolver localFileResolver() {
        return (href, base) -> {
            URI resolved;
            try {
                URI hrefUri = URI.create(href);
                resolved = hrefUri.isAbsolute() || base == null
                    ? hrefUri : URI.create(base).resolve(hrefUri);
            } catch (IllegalArgumentException e) {
                throw new TransformerException("Invalid URI in stylesheet: " + href, e);
            }
            String scheme = resolved.getScheme();
            if (scheme != null && !"file".equalsIgnoreCase(scheme)) {
                throw new TransformerException("External stylesheet access blocked: " + href);
            }
            Path path = scheme == null ? Path.of(href) : Path.of(resolved);
            return new StreamSource(path.toAbsolutePath().normalize().toFile());
        };
    }

    private static void checkCancelled(BooleanSupplier cancelled)
            throws OperationCancelledException {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new OperationCancelledException();
        }
    }
}
