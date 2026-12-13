package it.touchinformatica.xmleditor.model;

import java.nio.file.Path;

/**
 * Documento correntemente aperto: solo il suo path.
 *
 * <p>Testo e stato “modificato” vivono nell'EditorPane (l'unica fonte di
 * verità): tenerne una seconda copia qui significava duplicare il contenuto
 * in memoria e lasciare che invecchiasse senza che nessuno se ne accorgesse.</p>
 */
public class XmlDocument {

    private Path filePath;

    public XmlDocument(Path filePath) {
        this.filePath = filePath;
    }

    public Path getFilePath() { return filePath; }
    public void setFilePath(Path filePath) { this.filePath = filePath; }

    public String getFileName() {
        return filePath != null ? filePath.getFileName().toString() : "Untitled";
    }
}
