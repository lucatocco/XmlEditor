<p align="center"><img src="install/xmleditor.svg" width="96" alt=""></p>

<h1 align="center">XmlEditor</h1>

<p align="center">
A free desktop XML editor that finds the right XSD on its own, takes you to the line
of every error, and formats XML even when it is broken.
</p>

<p align="center">
  <a href="https://github.com/lucatocco/XmlEditor/releases/latest"><img src="https://img.shields.io/github/v/release/lucatocco/XmlEditor?label=download" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/platform-Windows%20%7C%20Linux%20%7C%20macOS-blue" alt="Windows | Linux | macOS">
  <img src="https://img.shields.io/badge/language-English%20%7C%20Italiano%20%7C%20Espa%C3%B1ol%20%7C%20Fran%C3%A7ais%20%7C%20Deutsch%20%7C%20Portugu%C3%AAs-blue" alt="English | Italiano | Español | Français | Deutsch | Português">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-green" alt="MIT license"></a>
</p>

<p align="center"><img src="docs/images/workspace.png" alt="XmlEditor workspace in dark mode: file explorer, purchase order, XML outline and a Schematron error in the Problems panel"></p>

## Why XmlEditor

- **It finds the schema by itself.** Point it at a folder of XSD files once: every
  document is matched by its `schemaLocation`, its namespace or its root element, and
  the log says which schema was chosen and why. No dialog to fill in on every validation.
- **Errors you can act on.** Each validation error carries its line and column; click it
  and the editor jumps there. When the schema itself is broken — a missing import, an
  unknown type — you are told which schema file and which line, instead of one cryptic
  message.
- **Pretty print that never loses content.** Mixed content, CDATA and
  `xml:space="preserve"` are left alone. If the XML is not well-formed it is indented
  anyway, changing only the whitespace between tags, and the first error is reported.
- **Built for real-world files.** The encoding is detected from the byte order mark or the
  XML declaration, so a Latin-1 Italian e-invoice (FatturaPA) opens with its accents
  intact, and versioned schemas such as CBI or ISO 20022 are told apart by namespace.
- **Nothing else to install.** The installers bundle their own Java runtime.

---

## Installation

Download the installer for your system from the
**[latest release](https://github.com/lucatocco/XmlEditor/releases/latest)**. It bundles
a Java runtime, so **Java does not need to be installed** on the target machine.

**Windows** — download the `.msi` and run it. Windows shows a SmartScreen warning
because the installer is not code-signed: choose *More info* → *Run anyway*.

**Linux** — download the `.deb` and install it:

```bash
sudo apt install ./xmleditor_<version>_amd64.deb
sudo apt remove xmleditor            # to remove it
```

The application then appears among the installed applications, under Accessories,
and opens `.xml` and `.xsd` files on double click. The package is built on Ubuntu
22.04, so it installs on Ubuntu 22.04 and later, Debian 12 and Linux Mint 21/22.

**Linux without root** — on a machine where you have no administrator rights,
download the self-contained user bundle (`xmleditor-<version>-linux-x64-user.tar.gz`)
from the release, extract it anywhere and run its installer — no network and
no administrator rights needed, everything goes under `~/.local`:

```bash
tar -xzf xmleditor-<version>-linux-x64-user.tar.gz
cd xmleditor-<version>-linux-x64
./install-user.sh                             # installs the bundled app
./uninstall-user.sh                           # to remove it
```

From a source checkout the same script can also download the latest release,
use an archive you already have, use an extracted folder, or build from
source (JDK 21 + Maven):

```bash
./install/install-user.sh                     # downloads the latest release
./install/install-user.sh package.tar.gz      # or uses an archive you already have
./install/install-user.sh /path/to/XmlEditor  # or an already-extracted app folder
./install/install-user.sh --build             # or builds from source (JDK 21 + Maven)
./install/uninstall-user.sh                   # to remove it
```

Maintainers can build both Linux archives locally with
`./install/build-user-package.sh` (no fakeroot needed).

**macOS (Apple Silicon)** — run `brew install --cask lucatocco/tap/xmleditor`
using our [Homebrew tap](https://github.com/lucatocco/homebrew-tap),
or download the `.dmg` from the release and drag XML Editor into
Applications. The DMG is not code-signed, so Gatekeeper asks for confirmation
the first time (*Open Anyway* in Privacy & Security settings). The same
executable also works headless on every platform (`--help`/`--version`,
`validate`, `format`, `diff`, `xslt`, …) — see the command-line section in
the XML tools list above.

Everything goes under `~/.local` following the XDG conventions: the application in
`~/.local/share/xmleditor`, a `xmleditor` command in `~/.local/bin`, and a menu entry
in `~/.local/share/applications`. The archive carries its own Java runtime, so nothing
has to be installed system-wide.

---

## Features

### Tabs
| Action | Shortcut |
|--------|----------|
| New tab | Ctrl+T |
| Open folder | Ctrl+Shift+O |
| Toggle file explorer | Ctrl+B |
| Toggle XML structure | Ctrl+Shift+B |
| Toggle validation log | Ctrl+J |
| Toggle problems | Ctrl+Shift+J |
| Close tab | Ctrl+W |
| Next tab | Ctrl+Tab |
| Previous tab | Ctrl+Shift+Tab |

Each tab is an independent session with its own editor, tree, log and document state.

**Optional usage statistics** are off by default. Enable or revoke participation
in Settings. At opt-in and on subsequent launches, at most once per UTC day
per profile after successful delivery, the app sends one byte (`1` for the
first participation or `0` for a return) to Touch Informatica over HTTPS.
The server sees the source IP during the connection; the counter stores only
daily totals. No document, filename, identifier or OS is sent. The last
successful date stays in local preferences. Offline mode suppresses this signal.

**Workspace** — choose **File → Open folder** or drop a folder onto the window.
The explorer on the left loads directories as you expand them. Search by
filename across subfolders (case-insensitive, up to 300 results). Double-click
a file or press Enter to open it. Files already open are selected without
reloading. The refresh button rereads the folder; closing the folder keeps
your documents open. The project requires no extra files or metadata.

The left bar toggles the explorer, XML outline, validation log, problems and
dark theme. Drag dividers to resize panels. The last folder, explorer width,
panel visibility and theme are remembered. Use **File → Home** for recent
projects and documents. Home also appears when the last tab closes or there
is no document to restore at startup.

### File
| Action | Shortcut |
|--------|----------|
| New document | Ctrl+N |
| Open XML/XSD/TXT (multiple files at once) | Ctrl+O |
| Open by dropping files onto the window | drag and drop |
| Save | Ctrl+S |
| Save As | Ctrl+Shift+S |
| Recent files | File → Recent Files (persisted across sessions) |
| Exit | Alt+F4 |

### Edit
| Action | Shortcut |
|--------|----------|
| Undo | Ctrl+Z |
| Redo | Ctrl+Shift+Z |
| Cut | Ctrl+X |
| Copy | Ctrl+C |
| Paste | Ctrl+V |
| Select all | Ctrl+A |
| Find (with previous/next navigation) | Ctrl+F |
| Find & Replace (case/regex options) | Ctrl+H |
| Select matching tag pair | Ctrl+Shift+M |
| Format selection | Ctrl+Shift+F |
| Schema completion (elements/attributes/values) | Ctrl+Space |
| Go to line | Ctrl+G |
| Find a menu command | Ctrl+Shift+K |
| XML table view | Ctrl+Shift+T |
| Duplicate current line or selected lines | Ctrl+D |
| Move lines up / down | Alt+↑ / Alt+↓ |
| Comment / uncomment selection or line | Ctrl+/ |
| Rename paired or self-closing tag (caret inside tag) | F2 |
| Fold / expand multiline element | Ctrl+Shift+[ or double-click the line number |
| Expand all | Ctrl+Shift+] |
| Add / remove an extra caret | Alt+click |
| Select matching occurrences of selection or word | Ctrl+Shift+L |

### Settings
- **Language** — Settings → Language switches the whole interface between
  **English**, **Italiano**, **Español**, **Français**, **Deutsch** and
  **Português** immediately, without restarting. The choice is remembered; on
  first run the application follows your system language.
- **Appearance** — Settings → Dark Theme switches the interface to a dark
  stylesheet; View → Zoom In/Out (Ctrl + `+`/`-`, Ctrl+0 to reset) changes the
  editor font size. Both choices are remembered.
- **Updates** — at startup the application asks GitHub whether a newer release
  exists and, if so, shows its release notes with a button that opens the download
  page. It checks at most once a day, says nothing when there is nothing to say,
  and stays silent when the network is unavailable. Help → Check for Updates runs
  the same check on demand and always reports the outcome; Settings → Check for
  updates at startup turns the automatic one off.

  The application never downloads or installs anything by itself: installing needs
  administrator rights, and asking for them to self-update would be worse than the
  problem it solves.

### View
- **Word wrap** — toggle in the View menu, remembered per tab
- **Live validation** — optional toggle in the View menu: after a short pause
  the Problems panel is refreshed against the selected schema, without
  touching the log. Manual validation (Ctrl+E) fills the same panel.
- **Encoding** — the encoding is detected when a file is opened, from its byte order
  mark or its XML declaration, so a Latin-1 invoice opens with its accents intact.
  The View menu can still reload the file as UTF-8, ISO-8859-1, UTF-16 or Windows-1252.

### XML
| Action | Shortcut |
|--------|----------|
| Pretty Print | Ctrl+P |
| Minify | Ctrl+Shift+P |
| Validate (XSD/DTD/RELAX NG/Schematron) | Ctrl+E |
| Explore XSD schema | Ctrl+Shift+X |
| Set XSD folder | XML menu |
| Load a single schema | XML menu |
| XSD folder info | XML menu |

**Pretty Print** rebuilds the indentation from scratch, so running it repeatedly always
yields the same result. Mixed content (`<p>text <b>tag</b> text</p>`), CDATA sections and
subtrees marked `xml:space="preserve"` are left untouched, and the XML declaration is
rewritten to match the encoding the file will actually be saved with.

**The schema is chosen when the file is opened**, not when you press Validate, so
validation usually runs without asking anything. The folder is indexed once — every
schema's `targetNamespace` and the root elements it declares — and the document is
matched against it, from the most reliable criterion to the weakest:

1. a schema loaded manually for the current session (Load Single Schema —
   `.xsd`, `.dtd`, `.rng`, `.rnc` or `.sch`; folder matching above remains XSD-only)
2. the file named in the document's `xsi:schemaLocation` / `noNamespaceSchemaLocation`
3. **the schema whose `targetNamespace` is the namespace of the document's root
   element** — an exact match, version included
4. **a schema declaring the document's root element** as a global element; if several
   do, the last in natural name order wins (`...10.xsd` after `...9.xsd`), which is
   the most recent version
5. a schema with the same base name as the XML file (`invoice.xml` → `invoice.xsd`)
6. only if nothing matched, a dialog that shows the document's root element and
   namespace and lets you pick a schema from the folder **or load one from
   anywhere else** — nothing is preselected, because a document of a format the
   folder does not cover has no right answer in that list

The log says which schema was selected and why. For a folder of CBI schemas, where
file names carry the version (`CBIBdyPaymentRequest.00.04.00.xsd`) and the namespace
repeats it (`urn:CBI:xsd:CBIBdyPaymentRequest.00.04.00`), criterion 3 identifies the
right schema even when the XML file is named after the transaction rather than the
format. The XSD folder is remembered across restarts.

**Loading an XSD from anywhere** (`XML → Load Single Schema…`, or *Browse…* in the
schema picker) also copies it into the configured XSD folder, together with every
schema it reaches through `xs:import`, `xs:include` or `xs:redefine`, recursively.
The relative folder layout is preserved from the common ancestor of the files, so
relative `schemaLocation` values keep working; the folder is indexed recursively,
so imported schemas in subfolders stay discoverable. Remote imports (`http…`) are
skipped with a warning, and a failed copy never blocks validation — the file you
selected is used as-is in that case.

**Remote schemas** — if no local schema matches and the document's
`xsi:schemaLocation` (or `noNamespaceSchemaLocation`) points at an
`http(s)` URL, pressing validate (Ctrl+E) offers to download it:
**XML → Load Schema from URL…** does the same on demand for any URL you
type. The schema and every `xs:import`/`xs:include` it reaches are
downloaded into `~/.xmleditor/remote-schemas/` (10 MiB per file, 50 MiB and
50 files per set, 15 s per HTTP request, public HTTP(S) addresses only).
Absolute and relative imports are rewritten to local names. Complete snapshots
are reused for 24 hours, then refreshed with ETags where available. To use
only complete cached sets regardless of age, set the JVM property
`-Dxmleditor.offline=true`. Validation then runs against the
local copy, so the JAXP parser itself never fetches remote grammars.
Note that in `schemaLocation` the namespace and the location are separate
tokens: a FatturaPA namespace such as
`http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/v1.2` is an
identifier, not a downloadable schema. To override document hints after local
matching, create `~/.xmleditor/catalog.xml` in Java properties XML format:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">
<properties>
  <entry key="urn:example">https://example.org/schema.xsd</entry>
  <entry key="urn:example|V2">https://example.org/v2.xsd</entry>
</properties>
```

The optional key suffix after `|` matches the root's `versione` attribute.

**Italian electronic invoices** — Ctrl+E recognises FPR12 and FPA12 (1.2.4)
and FSM10 (1.0.3) by root, namespace and `versione`. After local matches and
custom catalog entries, the official FatturaPA URL takes priority over document
hints. Only schemas are downloaded. XML → Extract invoice attachment… saves a
selected Base64 attachment to a new file. Open a binary or Base64 CMS `.p7m`
to edit its embedded XML (50 MiB envelope limit); Save prompts for a separate XML.
Extraction does not verify signatures. XSD validation does not perform SdI checks.

**XML → Invoice preview** opens an A4 courtesy copy of the current editor text,
including unsaved edits. Zoom, navigate pages, print or export the same PDF.
Reopen the preview after edits. The Italian summary shows the parties, lines,
VAT, declared total (if present) and payment schedule. Each invoice body starts
on a new page. This is a summary, not a replacement for the source invoice.
Preview limits: 5 million XML characters (5 MB of XML for the CLI), 500 pages.

**Other grammars** — a manually loaded `.dtd` validates with a validating
parser restricted to that local file (plus its local includes), and
`.rng`/`.rnc` validate via Jing (RELAX NG). Errors land in the same
Problems panel; a broken grammar is reported as a schema problem. The CLI
`validate`/batch flows accept the same grammar files via `--schema`.

**ISO Schematron** — choose **XML → Load Single Schema** and select a local
`.sch` file (up to 5 MB). Press Ctrl+E to check business rules, or use Batch
Validate Folder to run the active `.sch` against every XML file in a folder.
SchXslt2 compiles the default phase to XSLT 3.0. Failed assertions are errors;
successful reports are warnings. Explicit `role="warning"` or `role="info"`
and `role="error"` or `role="fatal"` override these defaults. Click a problem
to jump to the matching line when available. Relative includes must stay
within the schema directory. Schematron reads the original files in place.

**Schema completion** — while typing a tag, attribute or enumerated value
(or with Ctrl+Space), suggestions come from the selected XSD, following
local imports/includes and showing `xs:documentation` where present.

**XML tools** (XML menu, all results open in a new tab or a dedicated dialog):
- **Explore XSD schema** — browse the current `.xsd` file including unsaved edits,
  the active schema, or a file selected from disk. Search the tree by name,
  type or constraint; Enter advances to the next match. Select a declaration
  for its attributes, follow a reference to its definition and use ← to return.
  Expand restrictions to see allowed values, patterns and limits. The viewer
  follows relative includes, imports and redefinitions within the main file’s
  directory tree. It lists unavailable dependencies without downloading them.
  Limits: 5 MB per file, 10 MB total, 50 files, 30,000 nodes, 128 levels;
  DOCTYPE is disabled.
- **Validation guidance** — the Problems panel explains common XSD errors,
  including missing attributes, unexpected elements, invalid values and
  unresolved references. Hover over a problem for the original diagnostic.
  Manual validation also keeps the technical message in the log.
- **XML table view** — select the path to use as rows. Attributes appear as
  `@id`, nested fields as `info/title` and repeated fields as `price[2]`.
  Double-click an existing cell to edit it; Enter commits, Esc cancels.
  Missing values (—), namespace declarations, embedded markup and values
  over 32,767 characters cannot be edited. Changes follow their XML nodes
  across views. **Apply to XML** transfers all changes to the editor as one
  undoable edit, preserving untouched source text and document order.
  Filter all columns or a single field and click column headers to sort.
  Export the visible rows in their current order to Excel `.xlsx` (text
  cells preserve leading zeros) or semicolon-separated UTF-8 CSV. The
  original XML is not saved by exporting. Limits: 5 million characters,
  150,000 elements and attributes, depth 128, 256 columns per view; documents
  with a DOCTYPE are not supported in this view.
- **XPath 3.1…** — evaluate expressions such as `//item/@code ! upper-case(.)`
  or `map{'total':sum(//price)}?total`. Document prefixes and the root default
  namespace are available automatically. Sequences return one row per item.
  Output is limited to 100,000 rows and 10 million characters.
- **XSLT 3.0 Transform…** — run an `.xsl`/`.xslt` stylesheet (with optional
  `name=value` parameters) using Saxon-HE. XML documents and includes loaded
  by the stylesheet must stay within its directory tree. Network access,
  external functions, secondary result documents and DTDs are disabled.
- **Compare with File…** — structural diff against another document in a
  filterable table (type, path, current vs. other values); double-click
  jumps to the element in the current document.
- **Compare Folders…** — diff two folder trees by relative path, with a
  summary of same/different/only-left/only-right files.
- **Batch Validate Folder…** — validate every `.xml` under a folder against
  its matched schema, with a summary dialog and CSV export.
- **Search in Files…** — recursive text/regex search (case-sensitive option)
  with clickable results, read line by line; after confirming, the same
  pattern can be replaced in all files (atomically, per file).
- **Generate Sample from XSD** and **Infer XSD from Document** — a minimal
  valid example from a schema, or a draft schema inferred from a sample.
- **Sort Attributes** — order every element's attributes by name, leaving the
  rest of the document untouched.
- **Convert** — XML ↔ JSON, XML → CSV and CSV → XML (root/row element names
  are configurable; headers are sanitised into valid element names).
- **Minify** (Ctrl+Shift+P) — the inverse of pretty print, preserving mixed
  content, CDATA and `xml:space="preserve"`.

With multiple carets, typing, pasting, deleting and inserting line breaks affect
all positions as a single undoable edit. Copy joins selections with newlines.
Esc, navigation or a regular click returns to one caret. Up to 256 carets are
supported; use Replace All for larger sets. Folding only hides paragraphs:
saving, validation and search still use the full XML. Click the + in the
margin to reopen a folded element.

Typing a `>` after a start tag inserts the matching closing tag; the tree's
context menu copies a node's XPath or XML subtree, jumps to the next element
with the same name, and expands/collapses the tree by level. Files changed
on disk while open are reported instead of being silently overwritten, open
tabs are restored at the next start, and modified documents keep a private
draft under `~/.xmleditor/drafts` that can be restored after a crash.

**Command line** — the same executable works headless (no GUI is opened):

```bash
xmleditor --help
xmleditor validate --schema invoice.xsd invoice.xml
xmleditor validate --schema rules.sch invoice.xml
xmleditor batch-validate --schema rules.sch invoices/
xmleditor validate --schema fatturapa invoice.xml invoice.xml.p7m
xmleditor invoice-pdf invoice.xml.p7m invoice.pdf
xmleditor validate --schema https://example.org/schemas/invoice.xsd invoice.xml
xmleditor validate --xsd-folder schemas batch.xml
xmleditor batch-validate --xsd-folder schemas ./documents
xmleditor format [--in-place] file.xml
xmleditor minify [--in-place] file.xml
xmleditor diff left.xml right.xml
xmleditor xslt --stylesheet style.xsl --param lang=en file.xml
```

Exit codes: `0` success, `1` validation/diff/transform failure, `2` usage or
I/O error — suitable for scripts and CI.

### Indicators
- **Asterisk in the tab title** (`* file.xml`) when there are unsaved changes
- **Status bar** with current line:column, total lines, encoding and line ending
- **Confirmation dialog** before closing or replacing a document with unsaved changes
- **Color-coded log** (green/orange/red) for every operation
- **Click a node in the tree** → selects that element's opening tag in the editor and
  scrolls to it, so the cursor lands on the tag you clicked rather than at the start
  of the line
- **Click an XSD error** → jumps to the offending line in the editor
- **Breadcrumb** — the open-element path at the caret is shown above the
  editor; each segment is clickable, and the current element's opening and
  closing tags stay highlighted while you type
- **Tree filter** — type in the filter box above the structure tree to keep
  only matching elements (and their ancestors)
- **Problems panel** — validation results as a clickable list next to the log
- **External changes** — a file modified on disk while open is reported, with
  a choice to reload or keep your version
- **Huge one-line files** — lines over ~8K characters are broken between tags
  on open (with a warning in the log; saving keeps the inserted breaks), and
  draft autosave and live validation are disabled over 5 MB so a
  minified 55 MB file stays editable instead of exhausting memory. The
  structure tree shows a partial preview (first nodes) for large files
  instead of nothing, and a single unsplittable line over ~1M chars enables
  word wrap with a warning. Pretty
  print over 5 MB is streamed (StAX) without building a DOM, so it works
  within a few hundred MB of heap instead of running out of memory. Large
  transforms run file-to-file via temporary files, compiled schemas are
  cached (invalidated when the schema or an imported file changes), and
  long-running operations can be cancelled from the status bar or with Esc;
  DOM-based tools (XPath, diff, conversions, inference) refuse documents
  over 5 MB instead of exhausting memory
- **Last cursor position** is restored per file
- **The tree follows your edits**, rebuilt shortly after you stop typing
- **Saving is atomic** — the file is written beside the original and moved into place,
  so an interrupted save cannot leave a truncated file behind

---

## Project structure

```
XmlEditor/
├── pom.xml                       ← single source of truth for the version
├── install/
│   ├── build-deb.sh              ← local DEB build with jpackage
│   ├── install-user.sh           ← install under ~/.local, no root needed
│   ├── uninstall-user.sh
│   ├── build-msi.ps1             ← local MSI build with jpackage
│   ├── install.sh                ← build from source and install (Linux)
│   ├── uninstall.sh
│   ├── install-windows.ps1
│   ├── bump-version.sh           ← version bump + git tag + release
│   ├── jpackage/                 ← desktop entry template used by jpackage
│   ├── linux-xml.properties      ← .xml file association
│   ├── linux-xsd.properties      ← .xsd file association
│   ├── xmleditor.desktop
│   ├── xmleditor.png             ← icon for the Linux package
│   └── xmleditor.svg
├── .github/workflows/
│   ├── build-packages.yml        ← MSI and DEB builds (also reusable)
│   └── release.yml               ← publishes a GitHub Release on every v* tag
└── src/main/
    ├── java/
    │   ├── module-info.java
    │   └── it/touchinformatica/xmleditor/
    │       ├── LauncherMain.java            ← entry point (GUI or headless CLI)
    │       ├── MainApp.java
    │       ├── model/XmlDocument.java
    │       ├── service/XmlService.java          ← pretty print + XSD validation (JDK only)
    │       ├── util/
    │       │   ├── AppInfo.java                 ← reads name and version at runtime
    │       │   ├── I18n.java                    ← interface texts, six languages
    │       │   ├── XmlSyntaxHighlighter.java
    │       │   ├── RecentFilesManager.java
    │       │   ├── LastPositionManager.java
    │       │   ├── XsdFolderManager.java   ← schema lookup + import into the folder
    │       │   └── SecureXmlParsing.java   ← anti-XXE parser configuration
    │       ├── view/
    │       │   ├── MainStage.java               ← window, menu bar, toolbar, tabs
    │       │   ├── EditorSession.java           ← one self-contained tab
    │       │   ├── EditorPane.java              ← CodeArea, undo/redo, encoding, word wrap
    │       │   ├── TreePane.java
    │       │   ├── SearchBar.java
    │       │   ├── LogPane.java
    │       │   └── StatusBar.java
    │       └── controller/MainController.java   ← one controller per tab
    └── resources/it/touchinformatica/xmleditor/
        ├── app.properties                       ← filtered by Maven, carries the version
        ├── i18n/
        │   ├── messages.properties              ← English (base language)
        │   ├── messages_it.properties           ← Italian
        │   ├── messages_es.properties           ← Spanish
        │   ├── messages_fr.properties           ← French
        │   ├── messages_de.properties           ← German
        │   └── messages_pt.properties           ← Portuguese
        └── css/editor.css
```

Adding a language means adding one `messages_<code>.properties` next to these and one
entry in `I18n.AVAILABLE`; `I18nTest` then checks it against the English catalog.

---

## Building from source

Requirements: JDK 21 or later and Maven 3.8 or later.

```bash
java -version
mvn -version
```

### Running from source

```bash
mvn javafx:run
```

### Building the packages yourself

```bash
./install/build-deb.sh                                              # Linux, needs fakeroot
powershell -ExecutionPolicy Bypass -File install\build-msi.ps1       # Windows, needs WiX
```

`install/install.sh` is still there to build from source and install into
`/opt/xmleditor`; it requires JDK 21 and Maven on the machine.

---

## Tests

```bash
mvn test
```

The suite covers the logic that has actually broken documents in the past: pretty
print idempotency, whitespace handling for mixed content and CDATA, encoding of
non-UTF-8 files, XSD schema lookup, and the translation catalogs — a key present in
one language but missing in the other fails the build. Tests also run in CI before
the MSI is built, on both JDK 21 and JDK 25.

---

## Releasing a new version

The version lives in **`pom.xml` only**. Everything else — the About dialog, the install
scripts, the MSI and the CI pipelines — reads it from there, so a release is a one-line
change:

```bash
./install/bump-version.sh 2.1.0 --push
```

This updates `pom.xml`, commits, creates the `v2.1.0` tag and pushes it. The tag triggers
`.github/workflows/release.yml`, which checks that the tag matches the version in
`pom.xml`, builds the Windows and Linux packages in parallel, and publishes a GitHub
Release with both installers attached. The Linux job also asserts that the package
carries a valid desktop entry, so a release can never ship without its menu shortcut.

Without `--push` nothing leaves your machine: the script prints the commands to run.

Versions must be `MAJOR.MINOR.PATCH` — jpackage rejects suffixes such as `-SNAPSHOT`
in the MSI's `--app-version`.

---

## Contributing

Found a file XmlEditor does not handle well, or a feature you miss?
[Open an issue](https://github.com/lucatocco/XmlEditor/issues) — a sample file, with any
sensitive data removed, makes it much faster to fix.

## License

XmlEditor is released under the [MIT License](LICENSE).

---

Developed by Luca Tocco — Touch Informatica S.r.l.s. — <https://www.touchinformatica.it>
