package it.touchinformatica.xmleditor;

import it.touchinformatica.xmleditor.cli.CliRunner;
import javafx.application.Application;

/**
 * Entry point effettivo dell’applicazione (packaging jpackage e `mvn javafx:run`).
 *
 * <p>Non estende `Application` di proposito: il lanciatore Java riconosce le
 * sottoclassi di `Application` e avvia il toolkit FX <em>prima</em> del `main`
 * (FXHelper), il che renderebbe impossibile la modalità CLI headless senza
 * display. Da qui si smista: argomenti CLI → `CliRunner`, altrimenti GUI.</p>
 */
public final class LauncherMain {

    private LauncherMain() {}

    public static void main(String[] args) {
        if (CliRunner.isCli(args)) {
            System.exit(CliRunner.run(args));
            return;
        }
        Application.launch(MainApp.class, args);
    }
}
