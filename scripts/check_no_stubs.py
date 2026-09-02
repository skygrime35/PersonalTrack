"""Detect unimplemented stubs in Kotlin source.

Rule (AGENTS.md § project conventions):
- ``TODO(...)`` / ``TODO()`` -- Kotlin's stdlib ``kotlin.TODO`` call, used as
  a function body or a statement, always flagged.
- ``throw NotImplementedError(...)`` (with or without a message) -- always
  flagged.
- ``throw UnsupportedOperationException("not implemented")`` or
  ``throw UnsupportedOperationException("TODO")`` (case-insensitive message
  match) -- flagged; other ``UnsupportedOperationException`` messages are a
  legitimate way to reject an operation on purpose and are not flagged.
- An expression-body function ``= TODO(...)`` -- flagged as a stub body.

Scan scope: ``app/src/main`` AND ``app/src/test`` (tests are not exempt --
a stubbed test is still an unimplemented stub).

This is a line-by-line regex scan, not a Kotlin parser. Each line is
stripped of a trailing ``//`` line comment (best-effort: does not account
for ``//`` appearing inside a string literal) before matching, so a marker
mentioned only in a comment is not flagged. Block comments (``/* ... */``)
and string-literal contents are not otherwise excluded -- this is a
deliberate simplicity/robustness trade-off, consistent with the sibling
checkers in this file (stdlib-only, no Kotlin grammar).

Usage:
    python3 scripts/check_no_stubs.py [--paths PATH [PATH ...]]

Exit 0 if no stub is found, 1 otherwise.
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

EXCLUDED_DIR_PARTS: tuple[str, ...] = ("build", ".gradle", ".git")
KOTLIN_EXTENSIONS: tuple[str, ...] = (".kt", ".kts")

# ``TODO(`` or ``TODO()`` -- kotlin.TODO stdlib call. Word-boundary before
# TODO avoids matching identifiers like ``myTODO(`` while still catching
# both the bare call and the message-carrying one.
_RE_KOTLIN_TODO: re.Pattern[str] = re.compile(r"\bTODO\s*\(")

_RE_THROW_NOT_IMPLEMENTED: re.Pattern[str] = re.compile(r"\bthrow\s+NotImplementedError\b")

_RE_THROW_UNSUPPORTED_STUB: re.Pattern[str] = re.compile(
    r'\bthrow\s+UnsupportedOperationException\s*\(\s*["\'](not\s+implemented|todo)["\']',
    re.IGNORECASE,
)

_RE_EXPRESSION_BODY_TODO: re.Pattern[str] = re.compile(r"=\s*TODO\s*\(")

# ---------------------------------------------------------------------------
# Types
# ---------------------------------------------------------------------------


class StubFinding(NamedTuple):
    """One occurrence of a detected stub."""

    path: str
    line_no: int
    kind: str  # "kotlin_todo" | "throw_not_implemented" | "throw_unsupported_stub" | "expression_body_todo"
    line: str


# ---------------------------------------------------------------------------
# File filtering
# ---------------------------------------------------------------------------


def collect_files(paths: list[Path]) -> list[Path]:
    """Recursively collect Kotlin files.

    Args:
        paths: Root directories or files.

    Returns:
        List of eligible files.
    """
    return _collect_files_common(paths, KOTLIN_EXTENSIONS, excluded_parts=EXCLUDED_DIR_PARTS)


# ---------------------------------------------------------------------------
# Comment stripping
# ---------------------------------------------------------------------------


def _strip_line_comment(line: str) -> str:
    """Best-effort removal of a trailing ``//`` line comment.

    Args:
        line: Raw source line.

    Returns:
        The line with anything from an unquoted ``//`` onward removed. Does
        not track multi-line strings/block comments -- deliberately simple.
    """
    in_string = False
    i = 0
    while i < len(line) - 1:
        ch = line[i]
        if ch == '"' and (i == 0 or line[i - 1] != "\\"):
            in_string = not in_string
        elif not in_string and ch == "/" and line[i + 1] == "/":
            return line[:i]
        i += 1
    return line


# ---------------------------------------------------------------------------
# Per-file scan
# ---------------------------------------------------------------------------


def scan_file(path: Path) -> list[StubFinding]:
    """Scan a Kotlin file line by line for stub markers.

    Args:
        path: File to scan.

    Returns:
        List of findings.
    """
    findings: list[StubFinding] = []
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return findings

    path_str = str(path)
    for line_no, raw_line in enumerate(lines, start=1):
        line = _strip_line_comment(raw_line)
        if not line.strip():
            continue

        if _RE_EXPRESSION_BODY_TODO.search(line):
            findings.append(StubFinding(path_str, line_no, "expression_body_todo", line.strip()[:120]))
        elif _RE_KOTLIN_TODO.search(line):
            findings.append(StubFinding(path_str, line_no, "kotlin_todo", line.strip()[:120]))

        if _RE_THROW_NOT_IMPLEMENTED.search(line):
            findings.append(StubFinding(path_str, line_no, "throw_not_implemented", line.strip()[:120]))

        if _RE_THROW_UNSUPPORTED_STUB.search(line):
            findings.append(StubFinding(path_str, line_no, "throw_unsupported_stub", line.strip()[:120]))

    return findings


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Detect unimplemented stubs (TODO(), throw NotImplementedError, "
        "throw UnsupportedOperationException(\"not implemented\"), expression-body = TODO())."
    )
    parser.add_argument(
        "--paths",
        nargs="+",
        metavar="PATH",
        help="Directories or files to scan (default: app/src/main app/src/test)",
    )
    return parser


def main() -> int:
    """Entry point.

    Returns:
        0 if no stub is found, 1 otherwise.
    """
    parser = _build_parser()
    args = parser.parse_args()

    root = Path(__file__).resolve().parent.parent

    if args.paths:
        scan_paths = [Path(p) for p in args.paths]
    else:
        scan_paths = [root / "app" / "src" / "main", root / "app" / "src" / "test"]

    files = collect_files(scan_paths)

    all_findings: list[StubFinding] = []
    for f in files:
        all_findings.extend(scan_file(f))

    if all_findings:
        print(f"FAIL -- {len(all_findings)} stub(s) found:")
        for finding in all_findings:
            print(f"  [FAIL]  {finding.path}:{finding.line_no}  [{finding.kind}]  {finding.line}")
        print()
        print("Resolution: implement the function, or record the gap in TODO.md if deferral is justified.")
        return 1

    print(f"OK -- {len(files)} file(s) analysed, no stub found.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
