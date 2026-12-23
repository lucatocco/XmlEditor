package it.touchinformatica.xmleditor.service;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Scarica uno schema remoto (e i suoi import locali relativi) in una cache
 * sotto la home dell’utente, così la validazione resta sul percorso locale
 * già sicuro e riproducibile. Solo `http`/`https`, timeout brevi, limiti di
 * dimensione/numero file: uno schema remoto ostile non deve poter riempire
 * il disco né trascinare risorse arbitrarie.
 */
public final class RemoteSchemaService {

    public record RemoteSchema(Path mainFile, URI uri, int downloadedFiles) {}

    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int MAX_FILES = 50;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    public static Path defaultCacheDir() {
        String override = System.getProperty("xmleditor.remoteSchemaCache");
        if (override != null && !override.isBlank()) return Path.of(override);
        return Path.of(System.getProperty("user.home"), ".xmleditor", "remote-schemas");
    }

    public RemoteSchema resolve(URI remoteUri) throws IOException, OperationCancelledException {
        return resolve(remoteUri, defaultCacheDir(), () -> false);
    }

    public RemoteSchema resolve(URI remoteUri, Path cacheDir)
            throws IOException, OperationCancelledException {
        return resolve(remoteUri, cacheDir, () -> false);
    }

    public RemoteSchema resolve(URI remoteUri, Path cacheDir, BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        Objects.requireNonNull(remoteUri, "remoteUri");
        String scheme = remoteUri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IOException("Only http/https schema URLs are supported: " + remoteUri);
        }
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;

        URI mainUri = remoteUri.normalize();
        URI baseDir = mainUri.resolve(".");
        Path root = cacheDir.resolve(keyFor(mainUri));
        Files.createDirectories(root);

        HttpClient client = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

        Map<URI, Path> downloaded = new LinkedHashMap<>();
        Deque<URI> queue = new ArrayDeque<>();
        queue.add(mainUri);
        while (!queue.isEmpty()) {
            if (isCancelled.getAsBoolean()) throw new OperationCancelledException();
            URI current = queue.removeFirst().normalize();
            if (downloaded.containsKey(current)) continue;
            if (downloaded.size() >= MAX_FILES) {
                throw new IOException("Too many remote schema files (limit " + MAX_FILES + ")");
            }
            Path local = localPathFor(root, baseDir, current);
            download(client, current, local);
            downloaded.put(current, local);

            if (hasExtension(current, "xsd")) {
                for (String location : schemaLocations(local)) {
                    try {
                        URI resolved = current.resolve(location);
                        String resolvedScheme = resolved.getScheme();
                        if (resolvedScheme != null
                                && ("http".equalsIgnoreCase(resolvedScheme)
                                    || "https".equalsIgnoreCase(resolvedScheme))
                                && !downloaded.containsKey(resolved.normalize())) {
                            queue.addLast(resolved.normalize());
                        }
                    } catch (IllegalArgumentException ignored) {
                        // schemaLocation non valida: la validazione locale la segnalerà.
                    }
                }
            }
        }
        return new RemoteSchema(downloaded.get(mainUri), mainUri, downloaded.size());
    }

    private static void download(HttpClient client, URI uri, Path local) throws IOException {
        if (local.getParent() != null) Files.createDirectories(local.getParent());
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(TIMEOUT)
            .header("Accept", "application/xml, text/xml, */*")
            .header("User-Agent", "XmlEditor")
            .GET()
            .build();
        HttpResponse<byte[]> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted: " + uri, e);
        }
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " for " + uri);
        }
        byte[] body = response.body();
        if (body.length > MAX_FILE_BYTES) {
            throw new IOException("Remote schema too large ("
                + (body.length / (1024 * 1024)) + " MB): " + uri);
        }
        Path tmp = Files.createTempFile(local.getParent(), ".download-", ".tmp");
        try {
            Files.write(tmp, body);
            try {
                Files.move(tmp, local, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, local, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static Path localPathFor(Path root, URI baseDir, URI current) {
        String relative = null;
        try {
            if (current.toString().startsWith(baseDir.toString())) {
                relative = baseDir.relativize(current).getPath();
            }
        } catch (IllegalArgumentException ignored) { }
        if (relative == null || relative.isBlank() || relative.contains("..")) {
            String host = current.getHost() == null ? "remote" : current.getHost();
            String path = current.getPath() == null ? "" : current.getPath();
            relative = host + path;
        }
        Path resolved = root;
        for (String segment : relative.split("/")) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) continue;
            resolved = resolved.resolve(sanitize(segment));
        }
        // Difesa in profondità: il percorso finale deve restare nella cache.
        if (!resolved.normalize().startsWith(root.normalize())) {
            resolved = root.resolve("schema.xsd");
        }
        if (Files.isDirectory(resolved) || resolved.equals(root)) {
            resolved = resolved.resolve("schema.xsd");
        }
        return resolved.normalize();
    }

    private static String sanitize(String segment) {
        return segment.replaceAll("[^A-Za-z0-9._\\-]", "_");
    }

    private static boolean hasExtension(URI uri, String extension) {
        String path = uri.getPath();
        return path != null && path.toLowerCase(Locale.ROOT).endsWith("." + extension);
    }

    private static List<String> schemaLocations(Path xsdFile) {
        List<String> locations = new ArrayList<>();
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        try (InputStream in = Files.newInputStream(xsdFile)) {
            XMLStreamReader reader = factory.createXMLStreamReader(in);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        String local = reader.getLocalName();
                        if ("import".equals(local) || "include".equals(local)
                                || "redefine".equals(local)) {
                            String location = reader.getAttributeValue(null, "schemaLocation");
                            if (location != null && !location.isBlank()) {
                                locations.add(location.trim());
                            }
                        }
                    }
                }
            } finally {
                try { reader.close(); } catch (XMLStreamException ignored) { }
            }
        } catch (IOException | XMLStreamException e) {
            // Schema non leggibile come XML: nessun import da seguire.
        }
        return locations;
    }

    private static String keyFor(URI uri) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(uri.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(uri.toString().hashCode());
        }
    }
}
