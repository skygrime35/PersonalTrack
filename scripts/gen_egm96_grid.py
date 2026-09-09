#!/usr/bin/env python3
"""Generate app/src/main/res/raw/egm96_15min.bin, the bundled EGM96 geoid undulation grid.

The app stores raw GNSS altitude, which is a height above the WGS84 *ellipsoid*. Every
elevation a user reads on a topographic map is a height above mean sea level (MSL, the
geoid). The difference is the geoid undulation N, roughly +45 to +51 m over France, and
converting between the two needs a grid of N -- there is no closed form.

Source: the EGM96 15-arc-minute geoid height grid published by NGA (public domain, a work
of the U.S. Government), redistributed by GeographicLib as a 16-bit PGM raster
(`egm96-15.pgm`, 1440x721, `height = Offset + Scale * pixel`). GeographicLib's own header
records the accuracy of reading that grid with bilinear interpolation, which is exactly what
`com.personaltrack.stats.elevation.Geoid` does: RMS 0.040 m, worst case 1.152 m.

Output format (little-endian), read by `Geoid.fromBytes`:

    offset  size  field
    0       4     magic, ASCII "EGMG"
    4       4     int32   rows
    8       4     int32   cols
    12      8     float64 lat0     latitude of row 0 (+90.0)
    20      8     float64 lon0     longitude of column 0 (-180.0)
    28      8     float64 latStep  degrees per row, signed (-0.25, north to south)
    36      8     float64 lonStep  degrees per column (+0.25, west to east)
    44      8     float64 scale    metres per stored unit (0.01, i.e. centimetres)
    52      ...   rows*cols int16, row-major, north to south, west to east

Undulations are stored in **centimetres** as int16: EGM96 spans about -107 m to +86 m, so
-10700..8600, comfortably inside int16 and a hundred times finer than the 1.5 m accuracy the
correction is expected to deliver. Decimetres were not needed.

The grid is re-indexed from the source's 0..359.75 longitude range to -180..+180 and gets a
duplicated column at +180 (identical to -180), so the Kotlin reader can bilinearly
interpolate anywhere on the globe with no antimeridian wrap-around special case. That costs
1442 bytes and removes a branch from the hot path.

Usage:
    python3 scripts/gen_egm96_grid.py                    # download, then write the resource
    python3 scripts/gen_egm96_grid.py --source FILE.pgm  # use an already-downloaded PGM
"""

from __future__ import annotations

import argparse
import io
import struct
import sys
import tarfile
import urllib.request
from pathlib import Path

# Tried in order; the first one that yields a readable PGM wins. All three serve the same
# NGA EGM96 15' dataset, they differ only in packaging and mirror.
SOURCE_URLS = (
    "https://downloads.sourceforge.net/project/geographiclib/geoids-distrib/egm96-15.tar.bz2",
    "https://sourceforge.net/projects/geographiclib/files/geoids-distrib/egm96-15.tar.bz2/download",
    "https://gitlab.com/geographiclib/geographiclib-data/-/raw/main/geoids/egm96-15.tar.bz2",
)

MAGIC = b"EGMG"
HEADER_BYTES = 52
LAT0 = 90.0
LON0 = -180.0
LAT_STEP = -0.25
LON_STEP = 0.25
SCALE_METRES = 0.01
EXPECTED_ROWS = 721
EXPECTED_COLS = 1441

REPO_ROOT = Path(__file__).resolve().parent.parent
OUTPUT = REPO_ROOT / "app/src/main/res/raw/egm96_15min.bin"


def download_pgm() -> bytes:
    """Returns the raw bytes of egm96-15.pgm, trying every mirror in SOURCE_URLS."""
    failures = []
    for url in SOURCE_URLS:
        try:
            print(f"fetching {url}")
            with urllib.request.urlopen(url, timeout=120) as response:
                payload = response.read()
            if url.endswith(".pgm"):
                return payload
            with tarfile.open(fileobj=io.BytesIO(payload), mode="r:bz2") as archive:
                for member in archive.getmembers():
                    if member.name.endswith(".pgm"):
                        extracted = archive.extractfile(member)
                        if extracted is not None:
                            print(f"  extracted {member.name} ({member.size} bytes)")
                            return extracted.read()
            failures.append(f"{url}: no .pgm inside the archive")
        except Exception as error:  # noqa: BLE001 - every failure mode is just "try the next mirror"
            failures.append(f"{url}: {error}")
    raise SystemExit("no source URL worked:\n  " + "\n  ".join(failures))


def parse_pgm(data: bytes) -> tuple[int, int, float, float, list[int]]:
    """Parses a 16-bit binary PGM (P5) with GeographicLib's Offset/Scale comments.

    Returns (cols, rows, offset_metres, scale_metres, pixels).
    """
    if not data.startswith(b"P5"):
        raise SystemExit("not a binary PGM (missing P5 magic)")
    offset_m: float | None = None
    scale_m: float | None = None
    tokens: list[bytes] = []
    cursor = 2
    # A PGM header is whitespace-separated tokens with '#' comments; GeographicLib hides the
    # offset/scale of the fixed-point encoding in those comments, so both are parsed here.
    while len(tokens) < 3:
        while cursor < len(data) and data[cursor : cursor + 1].isspace():
            cursor += 1
        if data[cursor : cursor + 1] == b"#":
            end = data.index(b"\n", cursor)
            comment = data[cursor:end].split()
            if len(comment) >= 3 and comment[1] == b"Offset":
                offset_m = float(comment[2])
            if len(comment) >= 3 and comment[1] == b"Scale":
                scale_m = float(comment[2])
            cursor = end + 1
            continue
        end = cursor
        while end < len(data) and not data[end : end + 1].isspace():
            end += 1
        tokens.append(data[cursor:end])
        cursor = end
    cursor += 1  # single whitespace byte between the header and the raster
    cols, rows, maxval = (int(token) for token in tokens)
    if maxval != 65535:
        raise SystemExit(f"expected a 16-bit PGM, got maxval {maxval}")
    if offset_m is None or scale_m is None:
        raise SystemExit("PGM header carries no Offset/Scale comment")
    raster = data[cursor : cursor + cols * rows * 2]
    if len(raster) != cols * rows * 2:
        raise SystemExit(f"truncated raster: {len(raster)} bytes for {cols}x{rows}")
    pixels = list(struct.unpack(f">{cols * rows}H", raster))
    return cols, rows, offset_m, scale_m, pixels


def build_grid(cols: int, rows: int, offset_m: float, scale_m: float, pixels: list[int]) -> bytes:
    """Re-indexes the source grid to lon -180..+180 and encodes it as int16 centimetres."""
    if rows != EXPECTED_ROWS:
        raise SystemExit(f"expected {EXPECTED_ROWS} rows (0.25 deg from 90N to 90S), got {rows}")
    out_cols = cols + 1  # duplicated +180 column, see the module docstring
    if out_cols != EXPECTED_COLS:
        raise SystemExit(f"expected {EXPECTED_COLS} output columns, got {out_cols}")
    half = cols // 2  # source column holding longitude 180, i.e. output column 0
    values: list[int] = []
    for row in range(rows):
        base = row * cols
        for col in range(out_cols):
            pixel = pixels[base + (half + col) % cols]
            centimetres = round((offset_m + scale_m * pixel) / SCALE_METRES)
            if not -32768 <= centimetres <= 32767:
                raise SystemExit(f"undulation out of int16 range at row {row} col {col}: {centimetres}")
            values.append(centimetres)
    header = MAGIC + struct.pack("<ii5d", rows, out_cols, LAT0, LON0, LAT_STEP, LON_STEP, SCALE_METRES)
    if len(header) != HEADER_BYTES:
        raise SystemExit(f"header is {len(header)} bytes, expected {HEADER_BYTES}")
    return header + struct.pack(f"<{len(values)}h", *values)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, help="local egm96-15.pgm instead of downloading")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    data = args.source.read_bytes() if args.source else download_pgm()
    cols, rows, offset_m, scale_m, pixels = parse_pgm(data)
    print(f"source grid {cols}x{rows}, height = {offset_m} + {scale_m} * pixel")
    grid = build_grid(cols, rows, offset_m, scale_m, pixels)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(grid)
    print(f"wrote {args.output} ({len(grid)} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
