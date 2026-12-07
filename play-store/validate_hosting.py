from html.parser import HTMLParser
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent / "hosting" / "public"
EMAIL = "chaskifood2@gmail.com"


class HtmlValidator(HTMLParser):
    pass


errors: list[str] = []
for relative in ("index.html", "privacy/index.html", "delete-account/index.html"):
    path = ROOT / relative
    if not path.is_file():
        errors.append(f"falta {relative}")
        continue
    text = path.read_text(encoding="utf-8")
    try:
        parser = HtmlValidator()
        parser.feed(text)
        parser.close()
    except Exception as error:  # pragma: no cover - defensive CLI feedback
        errors.append(f"{relative} no es HTML válido: {error}")
    if "PENDIENTE_" in text:
        errors.append(f"{relative} contiene un marcador pendiente")

privacy = (ROOT / "privacy/index.html").read_text(encoding="utf-8")
deletion = (ROOT / "delete-account/index.html").read_text(encoding="utf-8")
for name, text in (("privacy/index.html", privacy), ("delete-account/index.html", deletion)):
    if EMAIL not in text:
        errors.append(f"{name} no contiene el correo público")

for required in (
    "Chaski Food",
    "mailto:",
    "Datos que se eliminan",
    "Datos que pueden conservarse",
    "30 días calendario",
):
    if required not in deletion:
        errors.append(f"delete-account/index.html no contiene: {required}")

if errors:
    print("HOSTING NO LISTO")
    print("\n".join(f"- {error}" for error in errors))
    sys.exit(1)

print("HOSTING LISTO")
