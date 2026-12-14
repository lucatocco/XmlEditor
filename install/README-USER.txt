XML Editor — pacchetto Linux per l'utente corrente (senza root)
================================================================

Contenuto
---------
  XmlEditor/          applicazione (runtime Java incluso, non serve Java)
  install-user.sh     installatore automatico per il singolo utente
  uninstall-user.sh   rimozione dell'installazione utente
  xmleditor.png       icona per il menu Avvio/Applicazioni
  README-USER.txt     questo file

Installazione
-------------
1. Estrai questo archivio in una cartella qualsiasi.
2. Da quella cartella esegui:

       ./install-user.sh

   Non servono privilegi di amministratore e non serve la rete: l'app è
   già inclusa nel pacchetto.

L'installazione avviene sotto la home, seguendo le convenzioni XDG:
  ~/.local/share/xmleditor/       applicazione
  ~/.local/bin/xmleditor          comando da terminale
  ~/.local/share/applications/    voce nel menu applicazioni
  ~/.local/share/icons/.../apps/  icona

Se ~/.local/bin non è nel PATH, lanciare direttamente:
  ~/.local/share/xmleditor/bin/XmlEditor

Requisiti: Linux x86_64 con glibc recenti (Ubuntu 22.04+, Debian 12+,
Linux Mint 21/22 o equivalenti).

Rimozione
---------
Dalla cartella del pacchetto:

    ./uninstall-user.sh

Rimuove solo l'installazione utente sotto ~/.local; non tocca eventuali
installazioni di sistema (.deb).

---

XML Editor — Linux user package (no root required)
==================================================

Contents: XmlEditor/ (app with bundled Java runtime), install-user.sh,
uninstall-user.sh, README-USER.txt.

Install: extract this archive anywhere, then run ./install-user.sh.
Everything is installed under ~/.local (app, `xmleditor` command, menu
entry and icon). No administrator rights and no network are needed.
Remove it with ./uninstall-user.sh.
