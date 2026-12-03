from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent
MARKERS = ("PENDIENTE_", "TODO", "REEMPLAZAR")
errors = []
for path in ROOT.rglob("*"):
    if path.is_file() and path.suffix.lower() in {".md", ".html", ".css"}:
        text = path.read_text(encoding="utf-8")
        for marker in MARKERS:
            if marker in text:
                errors.append(f"{path.relative_to(ROOT)} contiene {marker}")

required = {
    ROOT / "assets" / "icon-512.png": (512, 512),
    ROOT / "assets" / "feature-graphic-1024x500.png": (1024, 500),
}
try:
    from PIL import Image
    for path, expected in required.items():
        if not path.is_file():
            errors.append(f"falta {path.relative_to(ROOT)}")
        elif Image.open(path).size != expected:
            errors.append(f"{path.relative_to(ROOT)} no mide {expected[0]}x{expected[1]}")
except ImportError:
    errors.append("Pillow no está instalado; no se validaron imágenes")

if errors:
    print("NO LISTO PARA PUBLICAR")
    print("\n".join(f"- {error}" for error in errors))
    sys.exit(1)
print("LISTO PARA PUBLICAR")
