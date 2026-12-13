package it.touchinformatica.xmleditor.util;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Gestisce la cartella XSD globale dell'applicazione.
 *
 * <p>La cartella viene persistita tramite Java Preferences API, quindi
 * sopravvive ai riavvii senza bisogno di file di configurazione esterni.</p>
 *
 * <p>La cartella viene scansionata in modo ricorsivo: gli schemi copiati da
 * {@link #importSchemaTree(Path)} possono stare anche in sottocartelle, senza
 * perdere la corrispondenza per nome file o per namespace. Quando nessuno
 * schema corrisponde, il chiamante riceve l'elenco completo per il selettore.</p>
 */
public class XsdFolderManager {


    private static final String PREF_KEY = "xsd_folder";

    private static final XMLInputFactory STAX = createStaxFactory();

    private final Preferences prefs;
    /** Letta anche dai thread in background (auto-selezione e importazione). */
    private volatile Path xsdFolder;

    // Indice degli schemi, ricostruito solo quando cartella o file cambiano
    private Path             indexedFolder;
    private List<FileStamp>  indexedStamps = List.of();
    private List<SchemaInfo> cachedIndex   = List.of();

    /** Impronta di uno schema: path, dimensione e mtime per invalidare la cache. */
    private record FileStamp(Path path, long size, FileTime modified) {}

    private static final Comparator<Path> NATURAL_PATH_ORDER =
        Comparator.comparing(p -> p.toString(), XsdFolderManager::naturalCompare);

    private static XMLInputFactory createStaxFactory() {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        // Gli schemi sono file locali, ma nessun motivo per risolvere entità esterne
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        return factory;
    }

    public XsdFolderManager() {
        this.prefs = Preferences.userNodeForPackage(XsdFolderManager.class);
        load();
    }

    // ──────────────────────────────────────────────
    // GETTER / SETTER
    // ──────────────────────────────────────────────

    public Optional<Path> getXsdFolder() {
        return Optional.ofNullable(xsdFolder);
    }

    /**
     * Imposta e persiste la cartella XSD.
     *
     * @param folder directory che contiene i file .xsd
     * @throws IllegalArgumentException se il path non è una directory
     */
    public void setXsdFolder(Path folder) {
        if (folder != null && !Files.isDirectory(folder)) {
            throw new IllegalArgumentException(I18n.t("error.notADirectory", folder));
        }
        this.xsdFolder = folder;
        save();
    }

    public void clearXsdFolder() {
        this.xsdFolder = null;
        prefs.remove(PREF_KEY);
    }

    // ──────────────────────────────────────────────
    // LOOKUP SCHEMA
    // ──────────────────────────────────────────────

    /**
     * Descrive uno schema della cartella: come si chiama, che namespace definisce
     * e quali elementi può avere come radice.
     */
    public record SchemaInfo(Path path, String targetNamespace, Set<String> rootElements) {}

    /** Elemento radice di un documento XML: nome e namespace. */
    public record DocumentRoot(String localName, String namespace) {}

    /** Come si è arrivati allo schema: serve a spiegarlo nel log. */
    public enum MatchKind {
        SCHEMA_LOCATION, NAMESPACE, ROOT_ELEMENT, FILE_NAME
    }

    /** Schema individuato per un documento, con il motivo della scelta. */
    public record SchemaMatch(Path path, MatchKind kind) {}

    /**
     * Cerca lo schema XSD più adatto al documento, dal criterio più affidabile
     * al più debole:
     *
     * <ol>
     *   <li>il file indicato da {@code xsi:schemaLocation} nel documento</li>
     *   <li>lo schema il cui {@code targetNamespace} è il namespace della radice:
     *       per i tracciati CBI è una corrispondenza esatta, versione compresa</li>
     *   <li>lo schema che dichiara come elemento globale la radice del documento</li>
     *   <li>lo schema con lo stesso nome del file XML</li>
     * </ol>
     *
     * @param root              radice del documento, o null se non ricavabile
     * @param xmlFileName       nome del file XML, o null se non ancora salvato
     * @param schemaLocationHint nome file estratto da schemaLocation, o null
     * @return schema trovato e criterio usato, oppure empty
     */
    public Optional<SchemaMatch> findSchemaFor(DocumentRoot root,
                                               String xmlFileName,
                                               String schemaLocationHint) {
        if (xsdFolder == null) return Optional.empty();

        if (schemaLocationHint != null) {
            Optional<Path> byHint = findMatchingSchema(schemaLocationHint);
            if (byHint.isPresent()) return Optional.of(new SchemaMatch(byHint.get(), MatchKind.SCHEMA_LOCATION));
        }

        if (root != null) {
            List<SchemaInfo> schemas = index();

            if (root.namespace() != null && !root.namespace().isBlank()) {
                for (SchemaInfo info : schemas) {
                    if (root.namespace().equals(info.targetNamespace())) {
                        return Optional.of(new SchemaMatch(info.path(), MatchKind.NAMESPACE));
                    }
                }
            }

            // Nessun namespace o nessuno schema con quel namespace: si ripiega
            // sull'elemento radice. Se più schemi lo dichiarano (tipicamente più
            // versioni dello stesso tracciato) si prende l'ultimo in ordine
            // naturale di nome (schema10 dopo schema9), cioè la più recente.
            List<SchemaInfo> byRoot = new ArrayList<>();
            for (SchemaInfo info : schemas) {
                if (info.rootElements().contains(root.localName())) byRoot.add(info);
            }
            if (!byRoot.isEmpty()) {
                return Optional.of(new SchemaMatch(byRoot.get(byRoot.size() - 1).path(), MatchKind.ROOT_ELEMENT));
            }
        }

        if (xmlFileName != null) {
            Optional<Path> byName = findMatchingSchema(xmlFileName);
            if (byName.isPresent()) return Optional.of(new SchemaMatch(byName.get(), MatchKind.FILE_NAME));
        }

        return Optional.empty();
    }

    // ──────────────────────────────────────────────
    // IMPORTAZIONE SCHEMI NELLA CARTELLA
    // ──────────────────────────────────────────────

    /** Esito di {@link #importSchemaTree(Path)}. */
    public record SchemaImportResult(Path mainSchema, int copiedFiles, List<String> warnings) {}

    /**
     * Copia uno XSD nella cartella configurata insieme a tutti gli schemi che
     * raggiunge tramite {@code xs:import}, {@code xs:include} e
     * {@code xs:redefine}, ricorsivamente.
     *
     * <p>La struttura relativa delle cartelle viene mantenuta a partire
     * dall'antenato comune dei file: così gli {@code schemaLocation} relativi
     * continuano a funzionare senza riscrivere gli XSD. La cartella viene
     * indicizzata in modo ricorsivo, quindi gli schemi finiti in una
     * sottocartella restano visibili al selettore e alla ricerca automatica.</p>
     *
     * @param source lo XSD scelto dall'utente
     * @return il path dello schema principale nella cartella, il numero di file
     *         copiati e gli avvisi (import remote, file mancanti, path non validi)
     * @throws IOException se la copia non riesce
     * @throws IllegalStateException se non è stata impostata una cartella XSD
     */
    public SchemaImportResult importSchemaTree(Path source) throws IOException {
        if (!isConfigured()) throw new IllegalStateException(I18n.t("error.noXsdFolder"));

        Path start = source.toAbsolutePath().normalize();
        LinkedHashSet<Path> sources = new LinkedHashSet<>();
        List<String> warnings = new ArrayList<>();
        Deque<Path> queue = new ArrayDeque<>();
        queue.add(start);

        // Primo passaggio: scopre tutto l'albero degli schemi referenziati.
        while (!queue.isEmpty()) {
            Path current = queue.removeFirst();
            if (!sources.add(current)) continue;   // visita anche i cicli di import
            for (String location : schemaLocations(current)) {
                Path imported = resolveLocation(current, location, warnings);
                if (imported != null) queue.addLast(imported);
            }
        }

        // Secondo passaggio: calcola le destinazioni, poi copia.
        Path folder = xsdFolder.toAbsolutePath().normalize();
        Path base = commonParent(sources);
        Map<Path, Path> destinations = new LinkedHashMap<>();
        for (Path current : sources) {
            Path destination;
            if (base != null) {
                destination = folder.resolve(base.relativize(current)).normalize();
            } else {
                // Nessun antenato comune (unità diverse): tutto in radice con
                // nomi univoci. I riferimenti relativi in questo caso non si
                // possono conservare, quindi l'utente viene avvisato.
                String name = current.getFileName().toString();
                String parent = current.getParent() != null
                    ? current.getParent().getFileName().toString() : "";
                int n = 1;
                destination = folder.resolve(parent + "_" + name).normalize();
                while (destinations.containsValue(destination)
                        || (Files.exists(destination) && !destination.equals(current))) {
                    destination = folder.resolve(parent + "_" + (++n) + "_" + name).normalize();
                }
                warnings.add(I18n.t("xsd.import.flattened", name));
            }
            // Difesa contro i path traversali: niente deve uscire dalla cartella.
            if (!destination.startsWith(folder)) {
                warnings.add(I18n.t("xsd.import.skipped", current.getFileName().toString()));
                continue;
            }
            destinations.put(current, destination);
        }

        int copied = 0;
        for (Path to : destinations.values()) {
            if (Files.isDirectory(to)) {
                throw new IOException("Destination is a directory: " + to);
            }
        }

        // Copia in staging e sposta solo a copie riuscite: un import a metà
        // non lascia la cartella con metà degli schemi nuovi e metà dei vecchi.
        Path staging = Files.createTempDirectory(folder, ".xmleditor-import-");
        try {
            Map<Path, Path> staged = new LinkedHashMap<>();
            for (Map.Entry<Path, Path> entry : destinations.entrySet()) {
                Path from = entry.getKey();
                Path to = entry.getValue();
                if (from.equals(to)) continue;   // era già nella cartella XSD
                Path stagedPath = staging.resolve(folder.relativize(to));
                if (stagedPath.getParent() != null) Files.createDirectories(stagedPath.getParent());
                Files.copy(from, stagedPath);
                staged.put(to, stagedPath);
            }
            for (Map.Entry<Path, Path> entry : staged.entrySet()) {
                Path to = entry.getKey();
                if (to.getParent() != null) Files.createDirectories(to.getParent());
                try {
                    Files.move(entry.getValue(), to,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(entry.getValue(), to, StandardCopyOption.REPLACE_EXISTING);
                }
                copied++;
            }
        } finally {
            deleteRecursively(staging);
        }

        Path main = destinations.getOrDefault(start, start);
        return new SchemaImportResult(main, copied, List.copyOf(warnings));
    }

    /** schemaLocation di import/include/redefine di uno schema, vuota se illeggibile. */
    private static List<String> schemaLocations(Path schema) {
        List<String> locations = new ArrayList<>();
        try (InputStream in = Files.newInputStream(schema)) {
            XMLStreamReader reader = STAX.createXMLStreamReader(in);
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    String local = reader.getLocalName();
                    if ("import".equals(local) || "include".equals(local)
                            || "redefine".equals(local)) {
                        String location = reader.getAttributeValue(null, "schemaLocation");
                        if (location == null) {
                            location = reader.getAttributeValue(
                                XMLConstants.W3C_XML_SCHEMA_NS_URI, "schemaLocation");
                        }
                        if (location != null && !location.isBlank()) locations.add(location.trim());
                    }
                }
            }
            reader.close();
        } catch (IOException | XMLStreamException e) {
            // Schema non leggibile: non ci sono import da copiare
        }
        return locations;
    }

    /** Risolve uno schemaLocation relativo al file che lo contiene. */
    private static Path resolveLocation(Path current, String location, List<String> warnings) {
        try {
            // Uno schema remoto non si può copiare: resta al suo indirizzo.
            var scheme = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*):").matcher(location);
            if (scheme.find()) {
                String s = scheme.group(1).toLowerCase(Locale.ROOT);
                // Su Windows "C:\..." è un path, non uno schema URL.
                boolean driveLetter = s.length() == 1 && location.length() > 2
                    && (location.charAt(2) == '\\' || location.charAt(2) == '/');
                if (!driveLetter && !"file".equals(s)) {
                    warnings.add(I18n.t("xsd.import.remote", location));
                    return null;
                }
                if ("file".equals(s)) {
                    Path resolved = Path.of(URI.create(location)).toAbsolutePath().normalize();
                    if (!Files.isRegularFile(resolved)) {
                        warnings.add(I18n.t("xsd.import.missing", location));
                        return null;
                    }
                    return resolved;
                }
            }
            String path = location;
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            int fragment = path.indexOf('#');
            if (fragment >= 0) path = path.substring(0, fragment);

            Path resolved = Path.of(path);
            if (!resolved.isAbsolute()) {
                Path parent = current.toAbsolutePath().getParent();
                resolved = parent != null ? parent.resolve(resolved) : resolved;
            }
            resolved = resolved.toAbsolutePath().normalize();
            if (!Files.isRegularFile(resolved)) {
                warnings.add(I18n.t("xsd.import.missing", location));
                return null;
            }
            return resolved;
        } catch (Exception e) {
            warnings.add(I18n.t("xsd.import.invalid", location));
            return null;
        }
    }

    /** Antenato comune: relativizzando da qui si conservano i path relativi degli import. */
    private static Path commonParent(Collection<Path> files) {
        Iterator<Path> it = files.iterator();
        if (!it.hasNext()) return null;
        Path base = it.next().getParent();
        while (base != null) {
            boolean containsAll = true;
            for (Path file : files) {
                if (!file.startsWith(base)) { containsAll = false; break; }
            }
            if (containsAll) return base;
            base = base.getParent();
        }
        return null;
    }

    private static void deleteRecursively(Path root) {
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) { }
                });
        } catch (IOException | RuntimeException ignored) {
            // Pulizia best-effort della cartella temporanea di staging.
        }
    }

    /**
     * Schemi della cartella con namespace ed elementi radice, in ordine di nome.
     *
     * <p>L'indice è tenuto in memoria e ricostruito solo quando la cartella cambia:
     * rileggere decine di schemi a ogni apertura di file sarebbe uno spreco.</p>
     */
    public synchronized List<SchemaInfo> index() {
        List<Path> schemas = listAvailableSchemas();
        List<FileStamp> stamps = schemas.stream().map(XsdFolderManager::stamp).toList();
        if (indexedFolder != null && indexedFolder.equals(xsdFolder)
            && indexedStamps.equals(stamps)) {
            return cachedIndex;
        }

        List<SchemaInfo> built = new ArrayList<>(schemas.size());
        for (Path schema : schemas) {
            built.add(readSchemaInfo(schema));
        }
        indexedFolder = xsdFolder;
        indexedStamps = stamps;
        cachedIndex   = List.copyOf(built);
        return cachedIndex;
    }

    private static FileStamp stamp(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            return new FileStamp(path, attrs.size(), attrs.lastModifiedTime());
        } catch (IOException e) {
            return new FileStamp(path, -1L, null);
        }
    }

    /**
     * Legge targetNamespace ed elementi globali di uno schema.
     * Si ferma appena esce dagli elementi di primo livello: non serve l'intero file.
     */
    private static SchemaInfo readSchemaInfo(Path schema) {
        String namespace = null;
        Set<String> roots = new LinkedHashSet<>();
        try (InputStream in = Files.newInputStream(schema)) {
            XMLStreamReader reader = STAX.createXMLStreamReader(in);
            int depth = 0;
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    depth++;
                    if (depth == 1) {
                        namespace = reader.getAttributeValue(null, "targetNamespace");
                    } else if (depth == 2 && "element".equals(reader.getLocalName())) {
                        String name = reader.getAttributeValue(null, "name");
                        if (name != null) roots.add(name);
                    }
                } else if (reader.getEventType() == XMLStreamConstants.END_ELEMENT) {
                    depth--;
                }
            }
            reader.close();
        } catch (IOException | XMLStreamException e) {
            // Schema illeggibile: resta nell'indice senza informazioni, così può
            // comunque essere scelto a mano dal selettore
        }
        return new SchemaInfo(schema, namespace, Set.copyOf(roots));
    }

    /**
     * Cerca uno schema con lo stesso nome del file indicato.
     * {@code fattura.xml} cerca {@code fattura.xsd}.
     */
    public Optional<Path> findMatchingSchema(String xmlFileName) {
        if (xsdFolder == null) return Optional.empty();

        String baseName = stripExtension(xmlFileName);
        Path candidate = xsdFolder.resolve(baseName + ".xsd");
        if (Files.isRegularFile(candidate)) return Optional.of(candidate);

        // Prova anche case-insensitive (utile su Linux), anche nelle sottocartelle
        return walkRegularFiles().stream()
            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                .equals((baseName + ".xsd").toLowerCase(Locale.ROOT)))
            .findFirst();
    }

    /**
     * Elenca tutti i file .xsd presenti nella cartella configurata.
     *
     * @return lista ordinata di path XSD, vuota se la cartella non è impostata
     *         o non contiene XSD
     */
    public List<Path> listAvailableSchemas() {
        // Ricorsivo: gli XSD importati possono finire in sottocartelle
        return walkRegularFiles().stream()
            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xsd"))
            .sorted(NATURAL_PATH_ORDER)
            .toList();
    }

    /**
     * Tutti i file regolari sotto la cartella configurata.
     *
     * <p>Usa `walkFileTree` invece di `Files.walk`: una sottocartella illeggibile
     * viene saltata (`visitFileFailed`) invece di far propagare
     * `UncheckedIOException` a chi sta semplicemente elencando gli schemi.</p>
     */
    private List<Path> walkRegularFiles() {
        if (xsdFolder == null || !Files.isDirectory(xsdFolder)) return List.of();
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(xsdFolder, Set.of(), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    // Cartelle di staging di un'importazione in corso: non sono schemi.
                    if (!dir.equals(xsdFolder)
                            && dir.getFileName() != null
                            && dir.getFileName().toString().startsWith(".xmleditor-import-")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) files.add(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return files;
        }
        return files;
    }

    /** Confronto “naturale”: `schema9` prima di `schema10`, come ci si aspetta dalle versioni. */
    static int naturalCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int startI = i;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                int startJ = j;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = stripLeadingZeros(a.substring(startI, i));
                String nb = stripLeadingZeros(b.substring(startJ, j));
                int cmp = Integer.compare(na.length(), nb.length());
                if (cmp != 0) return cmp;
                cmp = na.compareTo(nb);
                if (cmp != 0) return cmp;
            } else {
                int cmp = Character.compare(ca, cb);
                if (cmp != 0) return cmp;
                i++;
                j++;
            }
        }
        int cmp = Integer.compare(a.length() - i, b.length() - j);
        return cmp != 0 ? cmp : a.compareTo(b);
    }

    private static String stripLeadingZeros(String digits) {
        int i = 0;
        while (i < digits.length() - 1 && digits.charAt(i) == '0') i++;
        return digits.substring(i);
    }

    /**
     * Indica se la funzionalità è attiva (cartella impostata e accessibile).
     */
    public boolean isConfigured() {
        return xsdFolder != null && Files.isDirectory(xsdFolder);
    }

    // ──────────────────────────────────────────────
    // PERSISTENCE
    // ──────────────────────────────────────────────

    private void save() {
        if (xsdFolder != null) {
            prefs.put(PREF_KEY, xsdFolder.toAbsolutePath().toString());
        } else {
            prefs.remove(PREF_KEY);
        }
    }

    private void load() {
        String stored = prefs.get(PREF_KEY, null);
        if (stored != null) {
            Path p = Path.of(stored);
            if (Files.isDirectory(p)) xsdFolder = p;
            // Se la cartella non esiste più la ignoriamo silenziosamente
        }
    }

    // ──────────────────────────────────────────────
    // HELPERS
    // ──────────────────────────────────────────────

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }
}
