package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.testsupport.LocalHttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Download di schemi remoti (con import relativi) in cache locale. */
class RemoteSchemaServiceTest {

    private LocalHttpServer server;

    private static final String TYPES = """
        <?xml version="1.0"?>
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:types">
          <xs:complexType name="T">
            <xs:sequence><xs:element name="a" type="xs:string"/></xs:sequence>
          </xs:complexType>
        </xs:schema>
        """;

    private static final String MAIN = """
        <?xml version="1.0"?>
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:t="urn:types"
                   targetNamespace="urn:main" elementFormDefault="qualified">
          <xs:import namespace="urn:types" schemaLocation="types.xsd"/>
          <xs:element name="root" type="t:T"/>
        </xs:schema>
        """;

    @BeforeEach
    void startServer() throws IOException {
        server = new LocalHttpServer(Map.of(
            "/schemas/main.xsd", MAIN,
            "/schemas/types.xsd", TYPES));
    }

    @AfterEach
    void stopServer() throws IOException {
        if (server != null) server.close();
    }

    private URI uri(String path) {
        return URI.create(server.url(path));
    }

    @Test
    @DisplayName("scarica lo schema principale e i suoi import relativi")
    void downloadsSchemaAndImports(@TempDir Path cache) throws Exception {
        var resolved = new RemoteSchemaService().resolve(uri("/schemas/main.xsd"), cache);

        assertEquals(2, resolved.downloadedFiles());
        assertTrue(Files.isRegularFile(resolved.mainFile()));
        assertTrue(Files.readString(resolved.mainFile()).contains("urn:main"));
        Path types = resolved.mainFile().resolveSibling(Files.readString(resolved.mainFile())
            .split("schemaLocation=\"")[1].split("\"")[0]);
        assertTrue(Files.isRegularFile(types), "types.xsd importato non scaricato: " + types);
        URI url = uri("/schemas/main.xsd");
        Files.setLastModifiedTime(resolved.mainFile().getParent().getParent().resolve("current"),
            java.nio.file.attribute.FileTime.fromMillis(0));
        var refresh = new RemoteSchemaService().resolve(url, cache);
        assertEquals(2, refresh.downloadedFiles());
        assertEquals(resolved.mainFile(), refresh.mainFile());
        server.close();
        assertEquals(0, new RemoteSchemaService().resolve(url, cache).downloadedFiles());
    }

    @Test
    void refusesPrivateNetworksAndLocalImports(@TempDir Path cache) throws Exception {
        var service = new RemoteSchemaService();
        assertThrows(IOException.class, () -> service.resolve(URI.create("http://192.168.1.1/a"), cache));
        try (var other = new LocalHttpServer(Map.of("/a", MAIN.replace("types.xsd", "file:///tmp/types.xsd")))) {
            assertThrows(IOException.class, () -> service.resolve(URI.create(other.url("/a")), cache));
        }
    }

    @Test
    void absoluteImportWithoutExtension(@TempDir Path cache) throws Exception {
        try (var other = new LocalHttpServer(Map.of("/a", MAIN.replace("types.xsd", server.url("/schemas/types.xsd"))))) {
            var result = new XmlService().validate("<m:root xmlns:m='urn:main'><a/></m:root>",
                URI.create(other.url("/a")), cache);
            assertTrue(result.valid(), result.errors().toString());
        }
    }

    @Test
    @DisplayName("valida direttamente contro l’URI remoto")
    void validatesAgainstRemoteUri(@TempDir Path cache) throws Exception {
        var service = new XmlService();

        // `a` è dichiarato senza namespace nello schema types (form di default),
        // quindi nel documento deve stare senza namespace.
        var ok = service.validate("<root xmlns=\"urn:main\"><a xmlns=\"\">x</a></root>",
            uri("/schemas/main.xsd"), cache);
        assertTrue(ok.valid(), () -> ok.errors().toString());
        assertFalse(service.validate("<root xmlns=\"urn:main\"><b xmlns=\"\">x</b></root>",
            uri("/schemas/main.xsd"), cache).valid());
    }

    @Test
    @DisplayName("un 404 remoto è un errore di schema, non un crash")
    void remote404IsSchemaProblem(@TempDir Path cache) throws Exception {
        var result = new XmlService().validate("<root/>", uri("/schemas/missing.xsd"), cache);

        assertFalse(result.valid());
        assertTrue(result.schemaBroken(), () -> result.errors().toString());
    }

    @Test
    @DisplayName("il token annullato interrompe il download prima di scrivere")
    void cancellationStopsDownload(@TempDir Path cache) {
        assertThrows(OperationCancelledException.class,
            () -> new RemoteSchemaService().resolve(uri("/schemas/main.xsd"), cache, () -> true));
    }
}
