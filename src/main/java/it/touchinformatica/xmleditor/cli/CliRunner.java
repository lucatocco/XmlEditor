package it.touchinformatica.xmleditor.cli;

import it.touchinformatica.xmleditor.service.BatchValidationService;
import it.touchinformatica.xmleditor.service.OperationCancelledException;
import it.touchinformatica.xmleditor.service.RemoteSchemaService;
import it.touchinformatica.xmleditor.service.InvoiceService;
import it.touchinformatica.xmleditor.service.InvoicePdf;
import it.touchinformatica.xmleditor.service.XmlDiffService;
import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.service.XsltService;
import it.touchinformatica.xmleditor.util.AppInfo;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import org.xml.sax.SAXParseException;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Modalità a riga di comando, senza avviare JavaFX.
 *
 * <p>Codici di uscita: 0 successo, 1 validazione/trasformazione non riuscita
 * o differenze trovate, 2 errore di utilizzo o I/O.</p>
 */
public final class CliRunner {

    private static final Set<String> COMMANDS = Set.of(
        "validate", "batch-validate", "invoice-pdf", "format", "minify", "diff", "xslt", "help", "version");

    private static final String HELP = """
        XML Editor command line

        Usage:
          xmleditor --help | --version
          xmleditor validate (--schema <file|xsd-url|fatturapa> | --xsd-folder <dir>) <file.xml>...
          xmleditor batch-validate (--schema <file> | --xsd-folder <dir>) <folder>
          Local schemas: .xsd, .dtd, .rng, .rnc, .sch (ISO Schematron)
          xmleditor invoice-pdf <invoice.xml|invoice.xml.p7m> <output.pdf>
          xmleditor format [--in-place] <file.xml>...
          xmleditor minify [--in-place] <file.xml>...
          xmleditor diff <left.xml> <right.xml>
          xmleditor xslt --stylesheet <file.xsl> [--param name=value]... <file.xml>

        Exit codes: 0 ok, 1 validation/diff/transform failure, 2 usage or I/O error.
        """;

    private CliRunner() {}

    public static boolean isCli(String[] args) {
        return args != null && args.length > 0
            && (args[0].startsWith("-") || COMMANDS.contains(args[0]));
    }

    public static int run(String[] args) {
        return run(args, System.out, System.err);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            return dispatch(args, out, err);
        } catch (UsageException e) {
            err.println(e.getMessage());
            err.println("Error: run with --help for usage.");
            return 2;
        } catch (Exception e) {
            err.println("Error: " + e.getMessage());
            return 2;
        }
    }

    private static int dispatch(String[] args, PrintStream out, PrintStream err) throws Exception {
        if (args == null || args.length == 0) {
            throw new UsageException("No command given");
        }
        String command = args[0];
        String[] rest = Arrays.copyOfRange(args, 1, args.length);

        return switch (command) {
            case "--help", "-h", "help" -> {
                out.print(HELP);
                yield 0;
            }
            case "--version", "-v", "version" -> {
                out.println("XML Editor " + AppInfo.version());
                yield 0;
            }
            case "validate" -> validate(rest, out, err);
            case "invoice-pdf" -> {
                if (rest.length != 2 || !rest[1].toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    throw new UsageException("invoice-pdf requires an invoice and a .pdf output path");
                Path input = Path.of(rest[0]), output = Path.of(rest[1]);
                if (Files.exists(output) && Files.isSameFile(input, output))
                    throw new UsageException("Input and output must be different");
                InvoicePdf.save(InvoicePdf.render(input), output);
                out.println(output);
                yield 0;
            }
            case "batch-validate" -> batchValidate(rest, out, err);
            case "format" -> format(rest, out, err, false);
            case "minify" -> format(rest, out, err, true);
            case "diff" -> diff(rest, out, err);
            case "xslt" -> xslt(rest, out, err);
            default -> throw new UsageException("Unknown command: " + command);
        };
    }

    // ──────────────────────────────────────────────
    // Comandi
    // ──────────────────────────────────────────────

    private static int validate(String[] args, PrintStream out, PrintStream err) throws Exception {
        ParsedArgs parsed = parse(args);
        String schemaOption = parsed.options().getOrDefault("schema", List.of())
            .stream().findFirst().orElse(null);
        java.net.URI remoteSchema = null;
        Path schema = null;
        if (schemaOption != null
                && (schemaOption.toLowerCase(java.util.Locale.ROOT).startsWith("http://")
                    || schemaOption.toLowerCase(java.util.Locale.ROOT).startsWith("https://"))) {
            try {
                remoteSchema = java.net.URI.create(schemaOption);
            } catch (IllegalArgumentException e) {
                throw new UsageException("Invalid schema URL: " + schemaOption);
            }
        } else if (schemaOption != null) {
            schema = Path.of(schemaOption);
        }
        Path xsdFolder = optionPath(parsed, "xsd-folder");
        if (schema == null && remoteSchema == null && xsdFolder == null) {
            throw new UsageException("validate requires --schema <xsd-or-url> or --xsd-folder <dir>");
        }
        if (parsed.files().isEmpty()) {
            throw new UsageException("validate requires at least one XML file");
        }
        XsdFolderManager folderManager = xsdFolder == null ? null : folderManager(xsdFolder, err);
        if (xsdFolder != null && folderManager == null) return 2;

        // Schema remoto: scaricato UNA volta (con gli import) e riusato per
        // tutti i file; un fallimento di download vale per tutti.
        Path localRemoteSchema = null;
        Exception remoteFailure = null;
        if (remoteSchema != null) {
            try {
                localRemoteSchema = new RemoteSchemaService().resolve(remoteSchema).mainFile();
            } catch (Exception e) {
                remoteFailure = e;
            }
        }

        XmlService validator = new XmlService();
        BatchValidationService service = new BatchValidationService(validator);
        boolean allOk = true;
        for (String name : parsed.files()) {
            Path file = Path.of(name);
            if ("fatturapa".equalsIgnoreCase(schemaOption)) {
                try {
                    String url = InvoiceService.officialSchema(file);
                    if (url == null) {
                        out.println("NO_SCHEMA\t" + file + "\tUnknown FatturaPA format");
                        allOk = false;
                        continue;
                    }
                    var result = validator.validate(file, java.net.URI.create(url));
                    out.println((result.valid() ? "VALID" : result.schemaBroken() ? "SCHEMA_INVALID" : "INVALID")
                        + "\t" + file + "\t" + url
                        + result.errors().stream().findFirst().map(e -> "\t" + e.message()).orElse(""));
                    if (!result.valid()) allOk = false;
                } catch (IOException e) {
                    out.println("ERROR\t" + file + "\t" + e.getMessage());
                    allOk = false;
                }
                continue;
            }
            if (remoteSchema != null) {
                if (remoteFailure != null) {
                    out.println("SCHEMA_INVALID\t" + file + "\t" + remoteSchema
                        + "\tRemote schema download failed: " + remoteFailure.getMessage());
                    allOk = false;
                    continue;
                }
                var result = validator.validate(file, localRemoteSchema);
                String status = result.valid() ? "VALID"
                    : result.schemaBroken() ? "SCHEMA_INVALID" : "INVALID";
                var first = result.errors().stream().findFirst();
                out.println(status + "\t" + file + "\t" + remoteSchema
                    + first.map(e -> "\t" + (e.line() > 0 ? "Line " + e.line() + ": " : "")
                        + e.message()).orElse(""));
                if (!result.valid()) allOk = false;
                continue;
            }
            BatchValidationService.Result result = schema != null
                ? service.validateOne(file, schema)
                : service.validateOne(file, folderManager);
            printResult(result, out);
            if (result.status() != BatchValidationService.Status.VALID) allOk = false;
        }
        return allOk ? 0 : 1;
    }

    private static int batchValidate(String[] args, PrintStream out, PrintStream err) throws Exception {
        ParsedArgs parsed = parse(args);
        Path xsdFolder = optionPath(parsed, "xsd-folder");
        Path schema = optionPath(parsed, "schema");
        if ((xsdFolder == null) == (schema == null))
            throw new UsageException("batch-validate requires either --schema <file> or --xsd-folder <dir>");
        if (parsed.files().size() != 1) {
            throw new UsageException("batch-validate requires exactly one folder");
        }
        Path folder = Path.of(parsed.files().get(0));
        if (!Files.isDirectory(folder)) {
            err.println("Error: not a directory: " + folder);
            return 2;
        }
        XsdFolderManager folderManager = xsdFolder == null ? null : folderManager(xsdFolder, err);
        if (xsdFolder != null && folderManager == null) return 2;
        if (schema != null && !Files.isRegularFile(schema)) {
            err.println("Error: not a schema file: " + schema);
            return 2;
        }

        var results = new BatchValidationService(new XmlService())
            .validateFolder(folder, folderManager, schema, () -> false, null);
        long valid = 0;
        long invalid = 0;
        long noSchema = 0;
        long other = 0;
        for (var result : results) {
            printResult(result, out);
            switch (result.status()) {
                case VALID -> valid++;
                case INVALID -> invalid++;
                case NO_SCHEMA -> noSchema++;
                case SCHEMA_INVALID, ERROR -> other++;
            }
        }
        out.printf("files=%d valid=%d invalid=%d noSchema=%d other=%d%n",
            results.size(), valid, invalid, noSchema, other);
        return valid == results.size() ? 0 : 1;
    }

    private static int format(String[] args, PrintStream out, PrintStream err, boolean minify)
            throws Exception {
        ParsedArgs parsed = parse(args);
        if (parsed.files().isEmpty()) {
            throw new UsageException((minify ? "minify" : "format") + " requires at least one file");
        }
        boolean failed = false;
        XmlService xmlService = new XmlService();
        for (String name : parsed.files()) {
            Path file = Path.of(name);
            try {
                Charset charset = detectCharset(file);
                Path temp = null;
                boolean moved = false;
                try {
                    temp = parsed.inPlace()
                        ? Files.createTempFile(file.toAbsolutePath().getParent(), ".xmleditor-cli-", ".tmp")
                        : Files.createTempFile("xmleditor-cli-", ".xml");
                    if (minify) {
                        String text = readText(file, charset);
                        Files.writeString(temp, xmlService.minify(text, charset), charset);
                    } else {
                        Charset outputCharset = parsed.inPlace() ? charset : StandardCharsets.UTF_8;
                        try {
                            xmlService.prettyPrint(file, charset, temp, outputCharset, () -> false);
                        } catch (SAXParseException malformed) {
                            // Come nella GUI: si formatta comunque cambiando solo gli spazi.
                            String text = readText(file, charset);
                            var result = xmlService.format(text, outputCharset);
                            Files.writeString(temp, result.text(), outputCharset);
                            err.println(file + ": " + malformed.getMessage());
                            failed = true;
                        }
                    }
                    if (parsed.inPlace()) {
                        moveAtomically(temp, file);
                        moved = true;
                    } else {
                        Files.copy(temp, out);
                        out.flush();
                    }
                } finally {
                    if (temp != null && !moved) {
                        try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
                    }
                }
            } catch (Exception e) {
                err.println("Error: " + file + ": " + e.getMessage());
                failed = true;
            }
        }
        return failed ? 1 : 0;
    }

    private static int diff(String[] args, PrintStream out, PrintStream err) throws Exception {
        ParsedArgs parsed = parse(args);
        if (parsed.files().size() != 2) {
            throw new UsageException("diff requires exactly two files");
        }
        Path left = Path.of(parsed.files().get(0));
        Path right = Path.of(parsed.files().get(1));
        if (Files.size(left) > XmlService.MAX_DOM_CHARS
                || Files.size(right) > XmlService.MAX_DOM_CHARS) {
            err.println("Error: document too large for diff (limit "
                + XmlService.MAX_DOM_CHARS + " chars)");
            return 2;
        }
        var entries = new XmlDiffService().compare(
            normalize(readText(left, detectCharset(left))),
            normalize(readText(right, detectCharset(right))));
        for (var entry : entries) {
            out.printf("%s\t%s\t%s%n", entry.kind(), entry.path(), entry.detail());
        }
        return entries.isEmpty() ? 0 : 1;
    }

    private static int xslt(String[] args, PrintStream out, PrintStream err) throws Exception {
        ParsedArgs parsed = parse(args);
        Path stylesheet = optionPath(parsed, "stylesheet");
        if (stylesheet == null) throw new UsageException("xslt requires --stylesheet <file.xsl>");
        if (parsed.files().size() != 1) throw new UsageException("xslt requires exactly one XML file");

        Map<String, String> params = new LinkedHashMap<>();
        for (String raw : parsed.options().getOrDefault("param", List.of())) {
            int eq = raw.indexOf('=');
            if (eq <= 0) throw new UsageException("Invalid --param (expected name=value): " + raw);
            params.put(raw.substring(0, eq), raw.substring(eq + 1));
        }

        Path input = Path.of(parsed.files().get(0));
        Path temp = Files.createTempFile("xmleditor-xslt-", ".xml");
        try {
            new XsltService().transform(input, stylesheet, temp, params, () -> false);
            Files.copy(temp, out);
            out.flush();
            return 0;
        } catch (OperationCancelledException e) {
            err.println("Error: cancelled");
            return 1;
        } catch (Exception e) {
            err.println("Error: " + e.getMessage());
            return 1;
        } finally {
            try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
        }
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

    private static void printResult(BatchValidationService.Result result, PrintStream out) {
        StringBuilder line = new StringBuilder(result.status().name())
            .append('\t').append(result.file());
        if (result.schema() != null) line.append('\t').append(result.schema());
        if (result.detail() != null && !result.detail().isBlank()) {
            line.append('\t').append(result.detail());
        }
        out.println(line);
    }

    private static XsdFolderManager folderManager(Path folder, PrintStream err) {
        XsdFolderManager manager = new XsdFolderManager();
        try {
            manager.setXsdFolder(folder);
            return manager;
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return null;
        }
    }

    private static String normalize(String text) {
        String s = text == null ? "" : text;
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        return s.replace("\r\n", "\n").replace("\r", "\n");
    }

    private static String readText(Path file, Charset charset) throws IOException {
        try {
            return Files.readString(file, charset);
        } catch (CharacterCodingException e) {
            return Files.readString(file, StandardCharsets.ISO_8859_1);
        }
    }

    private static Charset detectCharset(Path file) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(1024);
        }
        if (head.length >= 3
                && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (head.length >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (head.length >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        String declaration = new String(head, StandardCharsets.ISO_8859_1);
        Matcher m = Pattern.compile(
            "<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']").matcher(declaration);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim());
            } catch (Exception ignored) { }
        }
        return StandardCharsets.UTF_8;
    }

    private static void moveAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record ParsedArgs(Map<String, List<String>> options, List<String> files,
                              boolean inPlace) { }

    private static ParsedArgs parse(String[] args) throws UsageException {
        Map<String, List<String>> options = new HashMap<>();
        List<String> files = new ArrayList<>();
        boolean inPlace = false;
        Set<String> valueOptions = Set.of("schema", "xsd-folder", "stylesheet", "param");

        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if ("--in-place".equals(token)) {
                inPlace = true;
            } else if (token.startsWith("--")) {
                String name = token.substring(2);
                if (!valueOptions.contains(name)) {
                    throw new UsageException("Unknown option: " + token);
                }
                if (i + 1 >= args.length) {
                    throw new UsageException("Missing value for " + token);
                }
                options.computeIfAbsent(name, k -> new ArrayList<>()).add(args[++i]);
            } else {
                files.add(token);
            }
        }
        return new ParsedArgs(options, files, inPlace);
    }

    private static Path optionPath(ParsedArgs parsed, String name) {
        List<String> values = parsed.options().get(name);
        return values == null || values.isEmpty() ? null : Path.of(values.get(0));
    }

    private static final class UsageException extends Exception {
        UsageException(String message) {
            super(message);
        }
    }
}
