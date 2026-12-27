"""Merge compiled classes.dex into the aapt2-linked APK."""

from pathlib import Path
import sys
import zipfile


def main() -> None:
    base_apk = Path(sys.argv[1])
    dex_file = Path(sys.argv[2])
    output_apk = Path(sys.argv[3])

    with zipfile.ZipFile(base_apk, "r") as zin, zipfile.ZipFile(
        output_apk, "w"
    ) as zout:
        for info in zin.infolist():
            if info.filename == "classes.dex":
                continue
            data = zin.read(info.filename)
            zout.writestr(info, data)
        zout.writestr("classes.dex", dex_file.read_bytes(), zipfile.ZIP_DEFLATED)


if __name__ == "__main__":
    main()
