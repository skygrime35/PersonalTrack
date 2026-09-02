"""Recursive grep for forbidden markers (TODO/FIXME/XXX/HACK/OPTIMIZE/REVIEW).

Rule (AGENTS.md § Absolute guardrails, anti-TODO):
- Markers searched: TODO, FIXME, XXX, HACK, OPTIMIZE, REVIEW
- Word-boundary, case-sensitive UPPERCASE match only (avoids false positives
  on "review"/"Review", an everyday business word).
- Legitimate exemptions -- references into the backlog:
    * ``TODO §N``   (e.g. "TODO §7bis")
    * ``TODO.md``   (reference to the backlog file)
  These patterns are NOT counted as markers.

Note: Kotlin's stdlib ``TODO(...)`` call is a marker match here too (word
"TODO"), so it is reported by this script. It is ALSO reported by
``check_no_stubs.py`` under its own finer-grained "stub function body"
category -- the two scripts look at the same source for different reasons
and are expected to both flag it; this script does not special-case it away.

Scan scope:
- app/src/**/*.kt
- *.kts at the repo root and under app/
- scripts/*.py
- scripts/*.sh

Excluded: build/, .gradle/, .git/, and this script's own path.

Usage:
    python3 scripts/check_no_todos.py [--paths PATH [PATH ...]]

Exit 0 if OK (no unexempted marker found), 1 otherwise.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path
from typing import NamedTuple

from _check_common import collect_files as _collect_files_common

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

ALLOWED_EXTENSIONS: tuple[str, ...] = (".kt", ".kts", ".py", ".sh")

EXCLUDED_DIR_PARTS: tuple[str, ...] = (
    "build",
    ".gradle",
    ".git",
)

EXCLUDED_FILENAMES: tuple[str, ...] = (
    "TODO.md",  # basename (root backlog file)
    # check_no_stubs.py necessarily spells out "TODO(" literally, both in its
    # regex source and in the docstring documenting what it detects -- like
    # this script's own self-exclusion below, that is not a real marker.
    "check_no_stubs.py",
)

# Markers to detect (word-boundary, uppercase-only, per spec).
_MARKER_WORDS: tuple[str, ...] = (
    "TODO",
    "FIXME",
    "XXX",
    "HACK",
    "OPTIMIZE",
    "REVIEW",
)

_RE_MARKER: re.Pattern[str] = re.compile(r"\b(" + "|".join(_MARKER_WORDS) + r")\b")

# Exemptions: references into the backlog/decision log.
#   - ``TODO §N``   (e.g. "TODO §7bis")     -- TODO precedes the reference
#   - ``§N TODO``   (e.g. "§8.4 TODO)")     -- the reference precedes TODO
#   - ``TODO.md``                            -- reference to the backlog file
_RE_EXEMPT: re.Pattern[str] = re.compile(r"\bTODO\s*§|§[0-9A-Za-z.]+\s+TODO\b|\bTODO\.md\b")

# ---------------------------------------------------------------------------
# Types
# ---------------------------------------------------------------------------


class Finding(NamedTuple):
    """One occurrence of an unexempted marker."""

    path: str
    line_no: int
    line: str
    marker: str


# ---------------------------------------------------------------------------
# File filtering
# ---------------------------------------------------------------------------


def collect_files(paths: list[Path], self_path: Path) -> list[Path]:
    """Recursively collect files to scan.

    Args:
        paths: Root directories or files.
        self_path: This script's absolute path (self-exclusion).

    Returns:
        List of eligible files.
    """
    return _collect_files_common(
        paths,
        ALLOWED_EXTENSIONS,
        excluded_parts=EXCLUDED_DIR_PARTS,
        excluded_filenames=EXCLUDED_FILENAMES,
        self_path=self_path,
    )


# ---------------------------------------------------------------------------
# Per-file scan
# ---------------------------------------------------------------------------


def scan_file(path: Path) -> list[Finding]:
    """Scan a file line by line for unexempted markers.

    Args:
        path: File to scan.

    Returns:
        List of findings.
    """
    findings: list[Finding] = []
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return findings

    path_str = str(path)
    for line_no, line in enumerate(lines, start=1):
        if not _RE_MARKER.search(line):
            continue
        # A multi-marker line may mix exempt and non-exempt markers; check
        # each match individually.
        for m in _RE_MARKER.finditer(line):
            marker_word = m.group(1)
            # Only TODO has a §/md exemption; the other markers never do.
            if marker_word != "TODO" or not _RE_EXEMPT.search(line):
                findings.append(Finding(path_str, line_no, line.strip(), marker_word))
                break
    return findings


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Check the absence of TODO/FIXME/XXX/HACK/OPTIMIZE/REVIEW markers."
    )
    parser.add_argument(
        "--paths",
        nargs="+",
        metavar="PATH",
        help="Directories or files to scan (default: app/src, *.kts, scripts/)",
    )
    return parser


def main() -> int:
    """Entry point.

    Returns:
        0 if no unexempted marker is found, 1 otherwise.
    """
    parser = _build_parser()
    args = parser.parse_args()

    root = Path(__file__).resolve().parent.parent
    self_path = Path(__file__).resolve()

    if args.paths:
        scan_paths = [Path(p) for p in args.paths]
        files = collect_files(scan_paths, self_path)
    else:
        # app/src is scanned recursively for .kt; *.kts is scanned
        # non-recursively at the repo root and directly under app/ (build
        # scripts live there, not deep in the source tree); scripts/*.py
        # and scripts/*.sh are scanned non-recursively too.
        scan_paths = [
            root / "app" / "src",
            *sorted(root.glob("*.kts")),
            *sorted((root / "app").glob("*.kts")),
            *sorted((root / "scripts").glob("*.py")),
            *sorted((root / "scripts").glob("*.sh")),
        ]
        files = collect_files(scan_paths, self_path)

    files = sorted(set(files), key=str)

    all_findings: list[Finding] = []
    for f in files:
        all_findings.extend(scan_file(f))

    if all_findings:
        print(f"FAIL -- {len(all_findings)} forbidden marker(s) found:")
        for finding in all_findings:
            print(f"  [FAIL]  {finding.path}:{finding.line_no}  [{finding.marker}]  {finding.line[:120]}")
        print()
        print(
            "Resolution: remove the marker, implement the feature, or record it in "
            "TODO.md (referenced via 'TODO §N')."
        )
        return 1

    print(f"OK -- {len(files)} file(s) scanned, no forbidden marker.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
