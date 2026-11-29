"""Packages dist/: the KernelSU ZIP, the phone-specific recovery ZIP and SHA256SUMS.txt."""
import hashlib
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(__file__).resolve().parent.parent
dist = root / "dist"
properties = (root / "ksu-module/module.prop").read_text(encoding="utf-8").splitlines()
version = next(line.removeprefix("version=") for line in properties if line.startswith("version="))
ksu_package = f"hush-ksu-{version}.zip"
with ZipFile(dist / ksu_package, "w", ZIP_DEFLATED) as archive:
    for path in sorted((root / "ksu-module").rglob("*")):
        if path.is_file():
            archive.write(path, path.relative_to(root / "ksu-module").as_posix())
    archive.write(dist / "regionguard.apk", "backend.apk")
    # Loaded by the Zygisk loader at boot: the time zone of Chrome and Edge renderers.
    archive.write(dist / "regionguard-zygisk-arm64-v8a.so", "zygisk/arm64-v8a.so")
# Everything scripts/setup.ps1 -Restore needs for this phone, to keep apart from the project.
with ZipFile(dist / "regionguard-recovery.zip", "w", ZIP_DEFLATED) as archive:
    for relative in ("scripts/setup.ps1", "README.md", "dist/regionguard.apk", "backup/settings-backup.json",
                     "backup/browser-backup.json", "backup/device-id.txt"):
        archive.write(root / relative, relative)
names = ("regionguard.apk", "regionguard-probe.apk", "regionguard-zygisk-arm64-v8a.so", ksu_package, "regionguard-recovery.zip")
checksums = [hashlib.sha256((dist / name).read_bytes()).hexdigest() + "  " + name for name in names]
# Bytes, not text: on Windows write_text would turn the line ends into CRLF, which sha256sum -c rejects.
(dist / "SHA256SUMS.txt").write_bytes("".join(line + "\n" for line in checksums).encode("ascii"))
print(f"Packaged {ksu_package}, regionguard-recovery.zip and SHA256SUMS.txt")
