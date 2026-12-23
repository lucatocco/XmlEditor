package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.service.XmlService.*;
import net.sf.saxon.s9api.*;

import javax.xml.transform.stream.StreamSource;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** ISO Schematron → XSLT 3.0 → SVRL. I percorsi SVRL sono dati, mai codice da eseguire. */
final class SchematronService {
    private static final String SCH = "http://purl.oclc.org/dsdl/schematron";
    private static final String SVRL = "http://purl.oclc.org/dsdl/svrl";
    private static final String OPTIONS = "http://dmaus.name/ns/2023/schxslt";
    private final Processor processor = SaxonEngine.create();
    private XsltExecutable transpiler;
    private record Compiled(Path path, byte[] bytes, XsltExecutable rules) {}
    private Compiled cached;

    ValidationResult validate(StreamSource source, Path schema) {
        String file = schema.getFileName().toString();
        try {
            XsltExecutable rules = compile(schema.toRealPath());
            var builder = processor.newDocumentBuilder();
            builder.setLineNumbering(true);
            XdmNode document;
            try {
                document = builder.build(source);
            } catch (SaxonApiException ex) {
                return failure(ex, null);
            }
            var result = new XdmDestination();
            var runner = rules.load();
            runner.setInitialContextNode(document);
            runner.setDestination(result);
            runner.transform();
            return report(result.getXdmNode(), document);
        } catch (Exception ex) {
            return failure(ex, file);
        }
    }

    private static ValidationResult failure(Exception ex, String file) {
        int line = ex instanceof SaxonApiException sax ? Math.max(0, sax.getLineNumber()) : 0;
        return new ValidationResult(false, List.of(new ValidationError(line, 0,
            Objects.toString(ex.getMessage(), ex.toString()), Severity.FATAL, file)));
    }

    private synchronized XsltExecutable compile(Path schema) throws Exception {
        byte[] bytes;
        try (var in = Files.newInputStream(schema)) {
            bytes = in.readNBytes(XmlService.MAX_DOM_CHARS + 1);
        }
        if (bytes.length > XmlService.MAX_DOM_CHARS) throw new IOException("Schematron > 5 MB");
        if (cached != null && schema.equals(cached.path()) && Arrays.equals(bytes, cached.bytes()))
            return cached.rules();
        var source = new StreamSource(new ByteArrayInputStream(bytes), schema.toUri().toString());
        var node = processor.newDocumentBuilder().build(source);
        if (!node.children(SCH, "schema").iterator().hasNext()) throw new IOException("Expected Q{" + SCH + "}schema");
        if (transpiler == null) {
            try (var xsl = SchematronService.class.getResourceAsStream("/content/transpile.xsl")) {
                if (xsl == null) throw new FileNotFoundException("SchXslt2: content/transpile.xsl");
                var compiler = processor.newXsltCompiler();
                compiler.setParameter(new QName(OPTIONS, "check-assembled-schema"), new XdmAtomicValue(true));
                compiler.setParameter(new QName(OPTIONS, "compact-report"), new XdmAtomicValue(true));
                transpiler = compiler.compile(new StreamSource(xsl));
            }
        }
        var transform = transpiler.load();
        var resolver = SaxonEngine.localFiles(schema);
        boolean[] included = { false };
        transform.setResourceResolver(request -> {
            included[0] = true;
            return resolver.resolve(request);
        });
        var generated = new XdmDestination();
        transform.setInitialContextNode(node);
        transform.setDestination(generated);
        transform.transform();
        var rules = processor.newXsltCompiler().compile(generated.getXdmNode().asSource());
        // Con include rilegge l'insieme: un file secondario può cambiare da solo.
        cached = included[0] ? null : new Compiled(schema, bytes, rules);
        return rules;
    }

    private ValidationResult report(XdmNode report, XdmNode document) throws SaxonApiException {
        if (!report.children(SVRL, "schematron-output").iterator().hasNext())
            throw new SaxonApiException("Missing svrl:schematron-output");
        var issues = new ArrayList<XdmNode>();
        var locations = new HashSet<String>();
        var descendants = report.axisIterator(Axis.DESCENDANT);
        while (descendants.hasNext()) {
            var item = descendants.next();
            if (item.getNodeKind() != XdmNodeKind.ELEMENT || !SVRL.equals(item.getNodeName().getNamespaceUri().toString()))
                continue;
            switch (item.getNodeName().getLocalName()) {
                case "error" -> throw new SaxonApiException(item.getStringValue());
                case "failed-assert", "successful-report" -> {
                    issues.add(item);
                    if (item.attribute("location") != null) locations.add(item.attribute("location"));
                }
            }
        }
        var positions = new HashMap<String, XdmNode>();
        if (!locations.isEmpty()) {
            var selector = processor.newXPathCompiler().compile(
                "for $n in descendant-or-self::node() ! (., @*) return ($n, path($n))").load();
            selector.setContextItem(document);
            var nodes = selector.iterator();
            while (!locations.isEmpty() && nodes.hasNext()) {
                var node = (XdmNode) nodes.next();
                String path = nodes.next().getStringValue();
                if (locations.remove(path)) positions.put(path, node);
            }
        }
        var errors = new ArrayList<ValidationError>();
        for (var issue : issues) {
            String location = issue.attribute("location");
            XdmNode node = positions.get(location);
            if (node != null && node.getNodeKind() == XdmNodeKind.ATTRIBUTE) node = node.getParent();
            String role = Objects.toString(issue.attribute("role"), "").toLowerCase(Locale.ROOT);
            Severity severity = switch (role) {
                case "info", "warn", "warning", "information" -> Severity.WARNING;
                case "fatal", "error" -> Severity.ERROR;
                default -> issue.getNodeName().getLocalName().equals("successful-report") ? Severity.WARNING : Severity.ERROR;
            };
            String text = issue.getStringValue().strip().replaceAll("\\s+", " ");
            if (text.isEmpty()) text = Objects.toString(issue.attribute("test"), "Schematron");
            if (node == null && location != null) text += " (" + location + ")";
            errors.add(new ValidationError(node == null ? 0 : Math.max(0, node.getLineNumber()),
                node == null ? 0 : Math.max(0, node.getColumnNumber()), text, severity, null));
        }
        return new ValidationResult(errors.stream().allMatch(e -> e.severity() == Severity.WARNING), List.copyOf(errors));
    }
}
