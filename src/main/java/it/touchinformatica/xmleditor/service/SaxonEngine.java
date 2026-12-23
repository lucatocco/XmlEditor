package it.touchinformatica.xmleditor.service;

import net.sf.saxon.lib.EnvironmentVariableResolver;
import net.sf.saxon.lib.Feature;
import net.sf.saxon.lib.ResourceResolver;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.trans.XPathException;

import javax.xml.transform.stream.StreamSource;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Nessun provider JAXP globale. Solo i resolver espliciti possono leggere file locali. */
final class SaxonEngine {
    private SaxonEngine() {}

    static Processor create() {
        Processor processor = new Processor(false);
        processor.setConfigurationProperty(Feature.ALLOW_EXTERNAL_FUNCTIONS, false);
        processor.setConfigurationProperty(Feature.ALLOWED_PROTOCOLS, "");
        processor.setConfigurationProperty(Feature.XINCLUDE, false);
        processor.setConfigurationProperty(Feature.XML_PARSER_FEATURE.name + URLEncoder.encode(
            "http://apache.org/xml/features/disallow-doctype-decl", StandardCharsets.UTF_8), true);
        processor.setConfigurationProperty(Feature.ENVIRONMENT_VARIABLE_RESOLVER, new EnvironmentVariableResolver() {
            public Set<String> getAvailableEnvironmentVariables() { return Set.of(); }
            public String getEnvironmentVariable(String name) { return null; }
        });
        var config = processor.getUnderlyingConfiguration();
        config.setResourceResolver(request -> { throw blocked(request.uri); });
        config.setCollectionFinder((context, uri) -> { throw blocked(uri); });
        config.setUnparsedTextURIResolver((uri, encoding, cfg) -> { throw blocked(uri.toString()); });
        return processor;
    }

    private static XPathException blocked(String uri) {
        return new XPathException("External resource blocked: " + uri);
    }

    static ResourceResolver localFiles(Path main) throws IOException {
        Path root = main.toRealPath().getParent();
        return request -> {
            try {
                URI uri = URI.create(request.uri);
                if (!"file".equalsIgnoreCase(uri.getScheme()) || uri.getRawAuthority() != null
                        || uri.getPath().contains("\\") || uri.getPath().startsWith("//")) throw blocked(request.uri);
                Path path = Path.of(uri).normalize();
                if (!path.startsWith(root)) throw blocked(request.uri);
                path = path.toRealPath();
                if (!path.startsWith(root) || !Files.isRegularFile(path)) throw blocked(request.uri);
                return new StreamSource(path.toFile());
            } catch (IOException | IllegalArgumentException ex) {
                throw new XPathException(ex);
            }
        };
    }
}
