package it.touchinformatica.xmleditor.service;

/** Segnala che l'utente ha annullato un'operazione lunga in background. */
public final class OperationCancelledException extends Exception {

    public OperationCancelledException() {
        super("Operation cancelled");
    }
}
