"""Generate the three WinGet manifests from verified release metadata."""
import re
import sys
from pathlib import Path

PACKAGE = "TouchInformatica.XmlEditor"
REPO = "https://github.com/lucatocco/XmlEditor"
SCHEMA = "1.10.0"


def generate(version, digest, product, upgrade):
    if not re.fullmatch(r"\d+\.\d+\.\d+", version) or not re.fullmatch(r"[a-fA-F0-9]{64}", digest):
        raise ValueError("Invalid version or digest")
    for code in (product, upgrade):
        if not re.fullmatch(r"\{[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}\}", code):
            raise ValueError("Invalid MSI GUID")
    base = f"PackageIdentifier: {PACKAGE}\nPackageVersion: {version}\n"
    parts = {
        "version": ("", "DefaultLocale: en-US"),
        "defaultLocale": (".locale.en-US", f"""PackageLocale: en-US
Publisher: Touch Informatica S.r.l.s.
PublisherUrl: https://touchinformatica.it/
PublisherSupportUrl: {REPO}/issues
PackageName: XML Editor
PackageUrl: {REPO}
License: MIT
LicenseUrl: {REPO}/blob/v{version}/LICENSE
ShortDescription: Desktop XML editor with XSD validation, XPath, XSLT and Schematron.
Description: Edit XML files in a tabbed workspace with syntax highlighting, tree and table views, automatic schema matching, and batch validation. Includes a Java runtime.
Tags:
- editor
- schematron
- xml
- xpath
- xsd
- xslt
ReleaseNotesUrl: {REPO}/releases/tag/v{version}"""),
        "installer": (".installer", f"""InstallerType: wix
Scope: machine
Installers:
- Architecture: x64
  InstallerUrl: {REPO}/releases/download/v{version}/XML.Editor-{version}.msi
  InstallerSha256: {digest.upper()}
  ProductCode: '{product}'
  AppsAndFeaturesEntries:
  - DisplayName: XML Editor
    Publisher: Touch Informatica S.r.l.s.
    UpgradeCode: '{upgrade}'""")
    }
    for kind, (suffix, body) in parts.items():
        schema = f"https://aka.ms/winget-manifest.{kind}.{SCHEMA}.schema.json"
        yield f"{PACKAGE}{suffix}.yaml", (
            f"# yaml-language-server: $schema={schema}\n\n{base}{body}\n"
            f"ManifestType: {kind}\nManifestVersion: {SCHEMA}\n"
        )


if __name__ == "__main__":
    out = Path("winget")
    out.mkdir(exist_ok=True)
    for filename, content in generate(*sys.argv[1:]):
        (out / filename).write_text(content, encoding="utf-8")
