package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validazione in blocco di una cartella, senza dipendenze dall'interfaccia:
 * per ogni `.xml` trova lo schema (stessi criteri della GUI) e lo valida
 * leggendo il documento da file. Usato sia dal batch della GUI sia dalla CLI.
 */
public final class BatchValidationService {

    public enum Status { VALID, INVALID, NO_SCHEMA, SCHEMA_INVALID, ERROR }

    public record Result(Path file, Status status, Path schema, String detail, int line) {}

    private final XmlService xmlService;

    public BatchValidationService() {
        this(new XmlService());
    }

    public BatchValidationService(XmlService xmlService) {
        this.xmlService = xmlService;
    }

    public List<Result> validateFolder(Path folder, XsdFolderManager xsdFolderMgr,
                                       BooleanSupplier cancelled,
                                       BiConsumer<Integer, Integer> progress)
            throws IOException, OperationCancelledException {
        return validateFolder(folder, xsdFolderMgr, null, cancelled, progress);
    }

    public List<Result> validateFolder(Path folder, XsdFolderManager xsdFolderMgr, Path fixedSchema,
                                       BooleanSupplier cancelled, BiConsumer<Integer, Integer> progress)
            throws IOException, OperationCancelledException {
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        List<Path> files = collectXmlFiles(folder);
        List<Result> results = new ArrayList<>(files.size());
        for (int i = 0; i < files.size(); i++) {
            if (isCancelled.getAsBoolean()) throw new OperationCancelledException();
            if (progress != null) progress.accept(i + 1, files.size());
            results.add(fixedSchema == null ? validateOne(files.get(i), xsdFolderMgr)
                : validateOne(files.get(i), fixedSchema));
        }
        return List.copyOf(results);
    }

    public static List<Path> collectXmlFiles(Path folder) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()
                        && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml")) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return files;
    }

    public Result validateOne(Path file, XsdFolderManager xsdFolderMgr) {
        try {
            var root = detectDocumentRoot(file);
            String hint = extractSchemaLocationFilename(readHead(file, 8192));
            var match = xsdFolderMgr.findSchemaFor(root, file.getFileName().toString(), hint);
            if (match.isEmpty()) {
                return new Result(file, Status.NO_SCHEMA, null, "No matching schema", 0);
            }
            return validateWithSchema(file, match.get().path());
        } catch (Exception e) {
            return new Result(file, Status.ERROR, null, String.valueOf(e.getMessage()), 0);
        }
    }

    public Result validateOne(Path file, Path schema) {
        try {
            return validateWithSchema(file, schema);
        } catch (Exception e) {
            return new Result(file, Status.ERROR, schema, String.valueOf(e.getMessage()), 0);
        }
    }

    private Result validateWithSchema(Path file, Path schema) {
        var result = xmlService.validate(file, schema);
        if (result.valid()) {
            String detail = result.errors().stream().findFirst()
                .map(this::describe).orElse("");
            return new Result(file, Status.VALID, schema, detail, 0);
        }
        var first = result.errors().stream()
            .filter(e -> e.severity() != XmlService.Severity.WARNING)
            .findFirst().orElse(result.errors().isEmpty() ? null : result.errors().get(0));
        Status status = result.schemaBroken() ? Status.SCHEMA_INVALID : Status.INVALID;
        return new Result(file, status, schema, first == null ? "" : describe(first),
            first == null ? 0 : first.line());
    }

    private String describe(XmlService.ValidationError error) {
        return (error.line() > 0 ? "Line " + error.line() + ": " : "")
            + error.message();
    }

    /** Nome e namespace dell’elemento radice, fermandosi al primo elemento. */
    static XsdFolderManager.DocumentRoot detectDocumentRoot(Path path) {
        XsdFolderManager.DocumentRoot[] found = new XsdFolderManager.DocumentRoot[1];
        class Stop extends SAXException { }
        try (InputStream in = Files.newInputStream(path)) {
            InputSource source = new InputSource(in);
            source.setSystemId(path.toUri().toString());
            SecureXmlParsing.newSecureSAXParser().parse(source, new DefaultHandler() {
                @Override
                public void startElement(String uri, String localName, String qName, Attributes atts)
                        throws SAXException {
                    String name = (localName != null && !localName.isEmpty()) ? localName : qName;
                    found[0] = new XsdFolderManager.DocumentRoot(name, uri);
                    throw new Stop();
                }
            });
        } catch (Stop e) {
            // atteso: la radice è stata letta
        } catch (Exception e) {
            // documento non leggibile: si prosegue senza radice
        }
        return found[0];
    }

    /** Prime `maxBytes` del file decodificate 1:1 (prologo ASCII), per gli hint di schema. */
    static String readHead(Path path, int maxBytes) {
        try (InputStream in = Files.newInputStream(path)) {
            return new String(in.readNBytes(maxBytes), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            return "";
        }
    }

    /** Nome file da `xsi:schemaLocation` / `noNamespaceSchemaLocation` nella testata. */
    static String extractSchemaLocationFilename(String head) {
        if (head == null || head.isBlank()) return null;
        String text = head.length() > 2000 ? head.substring(0, 2000) : head;

        Matcher m1 = Pattern.compile(
            "noNamespaceSchemaLocation\\s*=\\s*[\"']([^\"']+)[\"']").matcher(text);
        if (m1.find()) return filenameOnly(m1.group(1));

        Matcher m2 = Pattern.compile(
            "(?:xsi:)?schemaLocation\\s*=\\s*[\"']([^\"']+)[\"']").matcher(text);
        if (m2.find()) {
            String[] tokens = m2.group(1).trim().split("\\s+");
            for (int i = 1; i < tokens.length; i += 2) {
                if (tokens[i].toLowerCase(Locale.ROOT).endsWith(".xsd")) {
                    return filenameOnly(tokens[i]);
                }
            }
            for (String token : tokens) {
                if (token.toLowerCase(Locale.ROOT).endsWith(".xsd")) return filenameOnly(token);
            }
        }
        return null;
    }

    private static String filenameOnly(String pathOrUrl) {
        int slash = Math.max(pathOrUrl.lastIndexOf('/'), pathOrUrl.lastIndexOf('\\'));
        return slash >= 0 ? pathOrUrl.substring(slash + 1) : pathOrUrl;
    }
}
