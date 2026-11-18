"""Check the absence of emoji in the project's documentation, strings and code.

Rule (AGENTS.md): no emoji anywhere. Scan scope:
- ``*.md`` at the repo root, and under ``AGENTS/``, ``DOCS/``, ``deploy/``,
  ``scripts/``.
- ``app/src/main/res/values*/strings.xml`` (all locale variants).
- Production Kotlin: ``app/src/main/**/*.kt`` and the ``*.gradle.kts`` build
  scripts. ``app/src/test`` is not scanned: waypoint emoji are user data there.
Not scanned: commit messages (no commit-msg hook).

Excluded: build/, .git/, AGENTS/graphify-out/.

Uses the same emoji regex as the error-registry checker: common emoji
Unicode ranges, deliberately excluding arrows (U+2190-21FF) and misc
symbols (U+2600-27BF, e.g. section sign) which are ordinary typography in
this documentation, not emoji.

Usage:
    python3 scripts/check_no_emoji.py [--paths PATH [PATH ...]]

Exit 0 if no emoji is found, 1 otherwise.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path
from typing import NamedTuple

EXCLUDED_DIR_PARTS: tuple[str, ...] = ("build", ".git", "graphify-out")

_RE_EMOJI: re.Pattern[str] = re.compile("[\U0001f300-\U0001faff\U0001f1e6-\U0001f1ff\U0000fe0f]")


class Finding(NamedTuple):
    """One occurrence of an emoji."""

    path: str
    line_no: int
    line: str


def _is_excluded(path: Path) -> bool:
    return any(part in EXCLUDED_DIR_PARTS for part in path.parts)


def collect_md_files(root: Path) -> list[Path]:
    """Collect Markdown files under the documented scan roots.

    Args:
        root: Repo root.

    Returns:
        List of ``*.md`` files at the repo root and under
        AGENTS/, DOCS/, deploy/, scripts/.
    """
    files: list[Path] = []
    for f in root.glob("*.md"):
        if f.is_file() and not _is_excluded(f):
            files.append(f)
    for sub in ("AGENTS", "DOCS", "deploy", "scripts"):
        d = root / sub
        if d.is_dir():
            for f in d.rglob("*.md"):
                if not _is_excluded(f):
                    files.append(f)
    return files


def collect_strings_xml(root: Path) -> list[Path]:
    """Collect every locale variant of the Android string resources.

    Args:
        root: Repo root.

    Returns:
        List of ``app/src/main/res/values*/strings.xml`` files.
    """
    res_dir = root / "app" / "src" / "main" / "res"
    if not res_dir.is_dir():
        return []
    return sorted(
        f for f in res_dir.glob("values*/strings.xml") if f.is_file() and not _is_excluded(f)
    )


def collect_kotlin_files(root: Path) -> list[Path]:
    """Collect production Kotlin sources and Gradle build scripts.

    Args:
        root: Repo root.

    Returns:
        ``app/src/main/**/*.kt`` plus ``*.gradle.kts`` at the root and in ``app/``.
    """
    main_dir = root / "app" / "src" / "main"
    files = [f for f in main_dir.rglob("*.kt") if not _is_excluded(f)] if main_dir.is_dir() else []
    for d in (root, root / "app"):
        files.extend(f for f in d.glob("*.gradle.kts") if f.is_file())
    return files


def scan_file(path: Path) -> list[Finding]:
    """Scan a file line by line for emoji.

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
        if _RE_EMOJI.search(line):
            findings.append(Finding(path_str, line_no, line.strip()[:120]))
    return findings


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Check the absence of emoji in docs, string resources and Kotlin.")
    parser.add_argument(
        "--paths",
        nargs="+",
        metavar="PATH",
        help="Files or directories to scan (default: documented doc/strings/Kotlin scope)",
    )
    return parser


def main() -> int:
    """Entry point.

    Returns:
        0 if no emoji is found, 1 otherwise.
    """
    parser = _build_parser()
    args = parser.parse_args()

    root = Path(__file__).resolve().parent.parent

    if args.paths:
        files: list[Path] = []
        for p in args.paths:
            path = Path(p)
            if path.is_file():
                files.append(path)
            elif path.is_dir():
                files.extend(f for f in path.rglob("*.md") if not _is_excluded(f))
                files.extend(f for f in path.rglob("strings.xml") if not _is_excluded(f))
                files.extend(f for f in path.rglob("*.kt") if not _is_excluded(f))
    else:
        files = collect_md_files(root) + collect_strings_xml(root) + collect_kotlin_files(root)

    files = sorted(set(files), key=str)

    all_findings: list[Finding] = []
    for f in files:
        all_findings.extend(scan_file(f))

    if all_findings:
        print(f"FAIL -- {len(all_findings)} emoji occurrence(s) found:")
        for finding in all_findings:
            print(f"  [FAIL]  {finding.path}:{finding.line_no}  {finding.line}")
        return 1

    print(f"OK -- {len(files)} file(s) scanned, no emoji found.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
