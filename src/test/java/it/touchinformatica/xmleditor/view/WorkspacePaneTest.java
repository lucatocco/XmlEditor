package it.touchinformatica.xmleditor.view;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkspacePaneTest {
    @TempDir Path root;

    @Test void browseOneLevelAndSearchNestedFilesWithoutFollowingLinks() throws Exception {
        var nested = Files.createDirectory(root.resolve("schemas"));
        var invoice = Files.createFile(nested.resolve("INVOICE.xsd"));
        Files.createFile(root.resolve("z.xml"));
        Files.createFile(root.resolve("A.xml"));
        if (!System.getProperty("os.name").startsWith("Windows"))
            Files.createSymbolicLink(nested.resolve("loop"), root);
        assertEquals(List.of("schemas", "A.xml", "z.xml"), WorkspacePane.list(root, "").stream()
            .map(WorkspacePane.Entry::name).toList());
        assertEquals(List.of(new WorkspacePane.Entry(invoice, false)), WorkspacePane.list(root, "invoice"));
        assertTrue(WorkspacePane.list(root, "missing").isEmpty());
    }

    @Test void missingRootIsReportedRatherThanShownAsEmpty() throws Exception {
        assertTrue(WorkspacePane.list(root, "").isEmpty());
        assertThrows(java.io.IOException.class, () -> WorkspacePane.list(root.resolve("gone"), ""));
    }
}
