#!/usr/bin/env python3
"""Build a Hubitat Bundle ZIP for AlarmDecoder Pro (namespace: kurtsanders).

Matches the Hubitat bundle layout:
  install.txt / update.txt:
    <namespace>
    <bundle name>
    driver <namespace>.<DriverFile>.groovy
    ...
    app <namespace>.<AppFile>.groovy
"""

from pathlib import Path
import zipfile

NAMESPACE = "kurtsanders"
BUNDLE_NAME = "AlarmDecoderPro"
ROOT = Path(__file__).resolve().parent
OUTPUT_ZIP = ROOT / "bundles" / f"{BUNDLE_NAME}.zip"


def build_bundle() -> Path:
    drivers = sorted((ROOT / "devices").glob("*.groovy"))
    apps = sorted((ROOT / "apps").glob("*.groovy"))

    lines = [NAMESPACE, BUNDLE_NAME]
    file_entries: list[tuple[str, Path]] = []

    for drv in drivers:
        arcname = f"{NAMESPACE}.{drv.name}"
        lines.append(f"driver {arcname}")
        file_entries.append((arcname, drv))

    for app in apps:
        arcname = f"{NAMESPACE}.{app.name}"
        lines.append(f"app {arcname}")
        file_entries.append((arcname, app))

    manifest = "\n".join(lines) + "\n"
    OUTPUT_ZIP.parent.mkdir(parents=True, exist_ok=True)

    with zipfile.ZipFile(OUTPUT_ZIP, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("install.txt", manifest)
        zf.writestr("update.txt", manifest)
        for arcname, src in file_entries:
            zf.write(src, arcname=arcname)

    return OUTPUT_ZIP


if __name__ == "__main__":
    out = build_bundle()
    print(f"Created {out}")
