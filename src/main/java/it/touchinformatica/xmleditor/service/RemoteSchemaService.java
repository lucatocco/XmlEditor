package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import okhttp3.*;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Snapshot immutabili: pubblica solo dopo aver risolto l'intero grafo XSD. */
public final class RemoteSchemaService {
    public record RemoteSchema(Path mainFile, URI uri, int downloadedFiles) {}
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final long LIMIT = 10L << 20;
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .callTimeout(Duration.ofSeconds(15))
        .dns(host -> {
            var addresses = Dns.SYSTEM.lookup(host);
            for (var address : addresses) checkAddress(address);
            return addresses;
        }).build();

    private static void checkAddress(InetAddress a) throws UnknownHostException {
        if (a.isLoopbackAddress() && Boolean.getBoolean("xmleditor.allowLoopback")) return;
        byte[] ip = a.getAddress();
        int first = ip[0] & 255, second = ip[1] & 255;
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()
                || (ip.length == 16 && ((first & 224) != 32 || (first == 32 && second == 2)))
                || (ip.length == 4 && (first == 0 || first >= 240
                    || (first == 100 && second >= 64 && second <= 127)
                    || (first == 198 && (second == 18 || second == 19))))) {
            throw new UnknownHostException("Non-public schema address: " + a.getHostAddress());
        }
    }

    public static Path defaultCacheDir() {
        return Path.of(System.getProperty("xmleditor.remoteSchemaCache",
            Path.of(System.getProperty("user.home"), ".xmleditor", "remote-schemas").toString()));
    }

    public RemoteSchema resolve(URI uri) throws IOException, OperationCancelledException {
        return resolve(uri, defaultCacheDir());
    }

    public RemoteSchema resolve(URI uri, Path cache) throws IOException, OperationCancelledException {
        return resolve(uri, cache, () -> false);
    }

    private static URI checked(URI uri) throws IOException {
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
            throw new IOException("Invalid HTTP(S) schema URL");
        if (uri.getHost().equalsIgnoreCase("www.w3.org") && uri.getScheme().equalsIgnoreCase("http"))
            uri = URI.create("https" + uri.toString().substring(4));
        return uri.normalize();
    }

    private static void check(BooleanSupplier cancelled) throws OperationCancelledException {
        if (cancelled.getAsBoolean()) throw new OperationCancelledException();
    }

    public RemoteSchema resolve(URI uri, Path cache, BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        check(cancelled);
        URI main = checked(uri);
        Path root = Files.createDirectories(cache.resolve("v2-" + key(main)));
        Path index = root.resolve("current");
        Properties previous = new Properties();
        if (Files.isRegularFile(index)) {
            try (var in = Files.newInputStream(index)) { previous.load(in); }
        }
        String oldId = previous.getProperty("snapshot", "");
        Path old = oldId.matches("set-[0-9]+") ? root.resolve(oldId) : null;
        boolean complete = old != null && previous.stringPropertyNames().stream()
            .filter(k -> k.endsWith(".xsd")).allMatch(k -> Files.isRegularFile(old.resolve(k)));
        boolean offline = Boolean.getBoolean("xmleditor.offline");
        String name = file(main);
        if (complete && Files.isRegularFile(old.resolve(name)) && (offline ||
                System.currentTimeMillis() - Files.getLastModifiedTime(index).toMillis()
                    < Duration.ofHours(24).toMillis()))
            return new RemoteSchema(old.resolve(name), uri, 0);
        if (offline) throw new IOException("Offline: no complete cached schema");

        Path stage = Files.createTempDirectory(root, "set-");
        boolean published = false;
        try {
            Properties next = new Properties();
            Set<URI> queue = new LinkedHashSet<>();
            queue.add(main);
            long total = 0;
            int count = 0;
            while (!queue.isEmpty()) {
                check(cancelled);
                URI current = queue.iterator().next();
                queue.remove(current);
                String local = file(current);
                if (next.containsKey(local)) continue;
                if (next.size() >= 50) throw new IOException("Too many schema files");
                String tag = complete ? previous.getProperty(local, "") : "";
                Download result = fetch(current, tag, cancelled);
                Path raw = stage.resolve(local + ".raw");
                if (result.bytes == null) {
                    Files.copy(old.resolve(raw.getFileName()), raw);
                } else {
                    Files.write(raw, result.bytes);
                    count++;
                }
                total += Files.size(raw);
                if (total > 50L << 20) throw new IOException("Schema set exceeds 50 MiB");
                rewrite(raw, stage.resolve(local), result.base, queue);
                next.setProperty(local, result.etag);
            }
            check(cancelled);
            if (complete && next.size() + 1 == previous.size()) {
                boolean same = true;
                for (String local : next.stringPropertyNames()) {
                    if (!next.getProperty(local).equals(previous.getProperty(local))
                            || Files.mismatch(stage.resolve(local), old.resolve(local)) != -1) {
                        same = false;
                        break;
                    }
                }
                if (same) {
                    Files.setLastModifiedTime(index, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                    return new RemoteSchema(old.resolve(name), uri, count);
                }
            }
            next.setProperty("snapshot", stage.getFileName().toString());
            Path tmp = Files.createTempFile(root, "index-", ".tmp");
            try {
                try (var out = Files.newOutputStream(tmp)) { next.store(out, null); }
                Files.move(tmp, index, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                published = true;
            } finally { Files.deleteIfExists(tmp); }
            return new RemoteSchema(stage.resolve(name), uri, count);
        } finally {
            if (!published) {
                try (var paths = Files.newDirectoryStream(stage)) {
                    for (Path p : paths) Files.deleteIfExists(p);
                }
                Files.deleteIfExists(stage);
            }
        }
    }

    private record Download(URI base, byte[] bytes, String etag) {}

    private static Download fetch(URI uri, String tag, BooleanSupplier cancelled)
            throws IOException, OperationCancelledException {
        for (int i = 0; i <= 5; i++) {
            check(cancelled);
            HttpUrl url = HttpUrl.get(uri.toASCIIString());
            // OkHttp può saltare il resolver DNS per gli IP letterali.
            if (url.host().contains(":") || url.host().matches("[0-9.]+"))
                checkAddress(InetAddress.getByName(url.host()));
            Request.Builder request = new Request.Builder().url(url).header("User-Agent", "XmlEditor");
            if (!tag.isEmpty()) request.header("If-None-Match", tag);
            try (Response response = CLIENT.newCall(request.build()).execute()) {
                if (response.isRedirect()) {
                    String location = response.header("Location");
                    if (location == null) throw new IOException("Missing redirect URL");
                    URI target = checked(uri.resolve(location));
                    if (url.isHttps() && !"https".equalsIgnoreCase(target.getScheme()))
                        throw new IOException("Insecure redirect");
                    uri = target;
                    tag = "";
                    continue;
                }
                if (response.code() == 304 && !tag.isEmpty()) return new Download(uri, null, tag);
                if (response.code() != 200 || response.body() == null)
                    throw new IOException("HTTP " + response.code() + " for " + uri.getHost());
                var in = response.body().byteStream();
                var out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) != -1;) {
                    check(cancelled);
                    if (out.size() + n > LIMIT) throw new IOException("Schema exceeds 10 MiB");
                    out.write(buffer, 0, n);
                }
                return new Download(uri, out.toByteArray(), response.header("ETag", ""));
            }
        }
        throw new IOException("Too many redirects");
    }

    private static void rewrite(Path raw, Path target, URI base, Set<URI> queue) throws IOException {
        try {
            var factory = DocumentBuilderFactory.newNSInstance();
            SecureXmlParsing.harden(factory);
            var doc = factory.newDocumentBuilder().parse(raw.toFile());
            var root = doc.getDocumentElement();
            if (!XSD.equals(root.getNamespaceURI()) || !"schema".equals(root.getLocalName()))
                throw new IOException("Expected an XML Schema");
            var nodes = doc.getElementsByTagName("*");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element e = (Element) nodes.item(i);
                if (e.hasAttributeNS(XMLConstants.XML_NS_URI, "base"))
                    throw new IOException("Unsupported xml:base in remote XSD");
                if (!XSD.equals(e.getNamespaceURI()) || !e.hasAttribute("schemaLocation")) continue;
                if (!Set.of("import", "include", "redefine").contains(e.getLocalName()))
                    throw new IOException("Unexpected schemaLocation");
                URI dependency = checked(base.resolve(e.getAttribute("schemaLocation").trim()));
                queue.add(dependency);
                if (queue.size() > 50) throw new IOException("Too many schema files");
                e.setAttribute("schemaLocation", file(dependency));
            }
            // Serializzare la radice esclude il DOCTYPE legacy dello schema W3C XMLDSig.
            TransformerFactory.newDefaultInstance().newTransformer()
                .transform(new DOMSource(root), new StreamResult(target.toFile()));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid remote XSD: " + e.getMessage(), e);
        }
    }

    private static String file(URI uri) {
        String path = uri.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (!name.matches("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,80}\\.xsd")) name = "schema.xsd";
        return key(uri) + "-" + name;
    }

    private static String key(URI uri) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(uri.toASCIIString().getBytes(StandardCharsets.UTF_8)), 0, 12);
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
}
