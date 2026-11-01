#!/usr/bin/env python3
"""Fetch the real smartphone traces the GNSS bench replays (dev tooling, never the app).

Only what the bench needs is kept on disk: each phone log's header and `Fix` records (the Android
Location API fixes) and the ground-truth trajectory. Files already present are skipped, so
re-running is cheap. Three sources, all CC BY 4.0 (details: DOCS/research/tracking-precision-2/bench.md):

- google-2020: Google's "Android Raw GNSS Measurement Datasets for Precise Positioning" (ION GNSS+
  2020; Kaggle google/android-smartphones-high-accuracy-datasets, login required), read from a public
  GitHub mirror pinned to one commit through Git LFS media URLs. Car, Mountain View / San Francisco
  freeways, NovAtel SPAN truth. The later GSDC competition logs had their Fix records stripped.
- tau-hervanta-2023: Tampere University, Zenodo 8340005. Pedestrian, Hervanta campus (urban),
  suburb, lake/forest; geodetic backpack receiver, RTKLIB kinematic solution.
- uge-nantes-2024: Tampere University / Universite Gustave Eiffel, Zenodo 12566912. Pedestrian,
  open sky; NovAtel receiver on the walker's head, GrafNav PPK (scenario S1, acquisitions A7-A10).

The Zenodo archives (0.7 and 5.6 GB) are never downloaded whole: HTTP range requests read the zip
directory and only the members the bench uses.

Usage: python3 scripts/eval/fetch_datasets.py [--out /home/ubuntu/data/gnss-datasets]
"""

import argparse
import hashlib
import io
import sys
import urllib.request
import zipfile
from pathlib import Path

USER_AGENT = "PersonalTrack-gnss-bench/1.0 (personal dev tooling; low volume)"

GOOGLE_MEDIA = (
    "https://media.githubusercontent.com/media/RoshanBM/GNSS-Multipath-Detection-for-Reliable-Navigation/"
    "a14f70dc2b31190068e0c1b5edd32529e0511452/GNSS_Multipath_Project/data/01_raw"
)
# Every drive with FLP fixes, the urban-edge San Francisco drives with all three phones. The two
# 2020-07-17 Mi8 logs hold under 100 fixes and are left out.
GOOGLE_SELECTION: dict[str, list[str]] = {
    "2020-05-14-US-MTV-1": ["Pixel4"],
    "2020-05-14-US-MTV-2": ["Pixel4"],
    "2020-05-21-US-MTV-1": ["Pixel4XL"],
    "2020-05-21-US-MTV-2": ["Pixel4"],
    "2020-05-29-US-MTV-1": ["Pixel4"],
    "2020-05-29-US-MTV-2": ["Pixel4XL"],
    "2020-06-04-US-MTV-1": ["Pixel4"],
    "2020-06-05-US-MTV-1": ["Pixel4XL"],
    "2020-06-05-US-MTV-2": ["Pixel4"],
    "2020-06-11-US-MTV-1": ["Pixel4XL"],
    "2020-07-08-US-MTV-1": ["Pixel4"],
    "2020-08-03-US-MTV-1": ["Mi8", "Pixel4"],
    "2020-08-06-US-MTV-2": ["Mi8", "Pixel4XL"],
    "2020-09-04-US-SF-1": ["Mi8", "Pixel4", "Pixel4XL"],
    "2020-09-04-US-SF-2": ["Mi8", "Pixel4", "Pixel4XL"],
}

HERVANTA_ZIP = "https://zenodo.org/api/records/8340005/files/Android_GNSS_Dataset_Hervanta.zip/content"
HERVANTA_SCENARIOS = ["S2_dynamic_campus", "S3_dynamic_hervanta", "S4_dynamic_lake"]
HERVANTA_PHONES = ["GooglePixel7", "OnePlusNord2", "SamsungA52", "Xiaomi11"]

NANTES_ZIP = "https://zenodo.org/api/records/12566912/files/Android_GNSS_Dataset_Nantes.zip/content"
NANTES_ACQUISITIONS = ["A7", "A8", "A9", "A10"]
NANTES_PHONES = ["A52", "GP7"]
NANTES_PPK = "Android_GNSS_Dataset_Nantes/dataset/S1/Novatel_reference_for_A7_to_A10/Html/PPK_expe_AG.GE.kmz"


class HttpRangeFile(io.RawIOBase):
    """A read-only, seekable view of a remote file, one HTTP range request per read."""

    def __init__(self, url: str):
        super().__init__()
        self.url = url
        self.pos = 0
        head = urllib.request.Request(url, method="HEAD", headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(head, timeout=120) as response:
            self.size = int(response.headers["Content-Length"])

    def seekable(self) -> bool:
        return True

    def readable(self) -> bool:
        return True

    def tell(self) -> int:
        return self.pos

    def seek(self, offset: int, whence: int = 0) -> int:
        self.pos = {0: offset, 1: self.pos + offset, 2: self.size + offset}[whence]
        return self.pos

    def readinto(self, buffer) -> int:
        count = min(len(buffer), self.size - self.pos)
        if count <= 0:
            return 0
        headers = {"Range": f"bytes={self.pos}-{self.pos + count - 1}", "User-Agent": USER_AGENT}
        with urllib.request.urlopen(urllib.request.Request(self.url, headers=headers), timeout=300) as response:
            data = response.read()
        buffer[: len(data)] = data
        self.pos += len(data)
        return len(data)


def remote_zip(url: str) -> zipfile.ZipFile:
    return zipfile.ZipFile(io.BufferedReader(HttpRangeFile(url), buffer_size=4 << 20))


def keep_fix_lines(lines, target: Path) -> int:
    """Writes the comment and Fix lines of a log stream to target; returns the Fix count."""
    fixes = 0
    digest = hashlib.sha256()
    size = 0
    partial = target.with_name(target.name + ".part")
    with partial.open("wb") as out:
        for line in lines:
            size += len(line)
            digest.update(line)
            if line.startswith(b"#") or line.startswith(b"Fix,"):
                out.write(line)
                fixes += line.startswith(b"Fix,")
    if fixes == 0:
        partial.unlink()
        raise RuntimeError(f"no Fix record for {target}")
    partial.rename(target)
    target.with_name(target.name + ".sha256").write_text(f"{digest.hexdigest()}  {size} bytes (original log)\n")
    return fixes


def http_get(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}), timeout=300) as response:
        return response.read()


def fetch_google(root: Path) -> None:
    for drive, phones in GOOGLE_SELECTION.items():
        folder = root / "google-2020" / drive
        folder.mkdir(parents=True, exist_ok=True)
        for phone in phones:
            log = folder / f"{phone}_GnssLog.fix.txt"
            if not log.exists():
                url = f"{GOOGLE_MEDIA}/{drive}/{phone}_GnssLog.txt"
                request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
                with urllib.request.urlopen(request, timeout=300) as response:
                    print(f"google-2020 {drive}/{phone}: {keep_fix_lines(response, log)} Fix records")
            span = folder / f"SPAN_{phone}_10Hz.nmea"
            if not span.exists():
                data = http_get(f"{GOOGLE_MEDIA}/{drive}/SPAN_{phone}_10Hz.nmea")
                if data.startswith(b"version https://git-lfs"):
                    raise RuntimeError(f"LFS pointer instead of content for {span}")
                span.write_bytes(data)


def fetch_hervanta(root: Path) -> None:
    archive = remote_zip(HERVANTA_ZIP)
    for scenario in HERVANTA_SCENARIOS:
        folder = root / "tau-hervanta-2023" / scenario
        (folder / "reference").mkdir(parents=True, exist_ok=True)
        prefix = f"Android_GNSS_Dataset_Hervanta/{scenario}/"
        for info in archive.infolist():
            name = info.filename[len(prefix) :] if info.filename.startswith(prefix) else None
            if name and name.startswith("_reference/rover/") and name.endswith(".pos"):
                target = folder / "reference" / Path(name).name
                if not target.exists():
                    target.write_bytes(archive.read(info))
            elif name and name.startswith("raw/log_") and any(p in name for p in HERVANTA_PHONES):
                target = folder / (Path(name).stem + ".fix.txt")
                if not target.exists():
                    with archive.open(info) as stream:
                        print(f"tau-hervanta-2023 {scenario}/{target.name}: {keep_fix_lines(stream, target)} Fix records")


def fetch_nantes(root: Path) -> None:
    archive = remote_zip(NANTES_ZIP)
    folder = root / "uge-nantes-2024" / "S1"
    folder.mkdir(parents=True, exist_ok=True)
    ppk = folder / "PPK_expe_AG.GE.kmz"
    if not ppk.exists():
        ppk.write_bytes(archive.read(NANTES_PPK))
    for acquisition in NANTES_ACQUISITIONS:
        for phone in NANTES_PHONES:
            target = folder / acquisition / f"{phone}_Fix.csv"
            if not target.exists():
                target.parent.mkdir(exist_ok=True)
                target.write_bytes(archive.read(f"Android_GNSS_Dataset_Nantes/dataset/S1/{acquisition}/{phone}/Fix.csv"))
                print(f"uge-nantes-2024 S1/{acquisition}/{phone}: Fix.csv")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="/home/ubuntu/data/gnss-datasets")
    args = parser.parse_args()
    root = Path(args.out) / "raw"
    fetch_google(root)
    fetch_hervanta(root)
    fetch_nantes(root)
    return 0


if __name__ == "__main__":
    sys.exit(main())
