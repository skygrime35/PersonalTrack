"""Check anti-monolith size thresholds for Kotlin source (file, function).

Thresholds (AGENTS.md § project conventions):
- File     : 400 LOC max -- non-blank, non-comment lines (``//`` and
             ``/* ... */`` stripped before counting).
- Function : 75 LOC max -- heuristic: detects a ``fun`` declaration
             (top-level or member; ``@Composable`` functions are ordinary
             functions for this threshold, not exempt), then measures its
             body from the first ``{`` opening the body (i.e. outside the
             parameter list) to the matching closing ``}``, ignoring braces
             and parentheses that appear inside string/char literals or
             comments. Single-line expression-body functions (``= ...``,
             no ``{`` body) are not measured -- they cannot realistically
             exceed the threshold and are exempt by construction.

Allowlist: ``scripts/monolith_allowlist.txt`` (one repo-relative path per
line, ``#`` comments). A listed file gets a 600 LOC tolerance and is fully
exempt from the function-LOC check. Beyond 600 LOC even when allowlisted:
non-blocking WARNING.

Excluded: build/, .gradle/, .git/.

Usage:
    python3 scripts/check_file_size.py [--paths PATH [PATH ...]]

Exit 0 if no blocking violation, 1 otherwise.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path
from typing import NamedTuple

from _check_common import collect_files as _collect_files_common

FILE_LOC_LIMIT: int = 400
FILE_LOC_ALLOWLIST_TOLERANCE: int = 600
FUNC_LOC_LIMIT: int = 75

EXCLUDED_DIR_PARTS: tuple[str, ...] = ("build", ".gradle", ".git")
KOTLIN_EXTENSIONS: tuple[str, ...] = (".kt", ".kts")

# ``fun`` declaration: optional generic type params, optional receiver type
# (extension function, e.g. ``fun String.foo(``), then the function name and
# the opening parenthesis of the parameter list.
_RE_FUN: re.Pattern[str] = re.compile(
    r"\bfun\s+(?:<[^>]*>\s*)?"
    r"(?:[A-Za-z_][A-Za-z0-9_<>,.?\s]*\.)?"
    r"([A-Za-z_][A-Za-z0-9_]*)\s*\("
)


class Violation(NamedTuple):
    """A blocking size violation."""

    path: str
    kind: str  # "file" | "function"
    name: str
    loc: int
    limit: int


class SizeWarning(NamedTuple):
    """A non-blocking warning (allowlisted file exceeding the 600 LOC tolerance)."""

    path: str
    loc: int
    limit: int


# ---------------------------------------------------------------------------
# Allowlist
# ---------------------------------------------------------------------------


def load_allowlist(root: Path) -> set[str]:
    """Load ``monolith_allowlist.txt`` and return a set of relative paths.

    Args:
        root: Repo root.

    Returns:
        Set of repo-relative POSIX paths.
    """
    p = root / "scripts" / "monolith_allowlist.txt"
    if not p.exists():
        return set()
    result: set[str] = set()
    for raw in p.read_text(encoding="utf-8").splitlines():
        line = raw.split("#")[0].strip()
        if line:
            result.add(line.replace("\\", "/"))
    return result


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
# Comment/string stripping (shared basis for LOC counting and fun-scan)
# ---------------------------------------------------------------------------


def clean_source(text: str) -> str:
    """Blank out comments and string/char literal contents, preserving layout.

    Every stripped character is replaced by a space (newlines are kept as
    newlines) so line numbers and column offsets stay valid in the result.

    Args:
        text: Raw Kotlin source.

    Returns:
        Cleaned source of the same length, safe to regex/brace-scan without
        tripping on braces or parens quoted in strings or comments.
    """
    out = list(text)
    n = len(text)
    i = 0
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = i
            while j < n and text[j] != "\n":
                out[j] = " "
                j += 1
            i = j
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            j = i
            out[j] = out[j + 1] = " "
            j += 2
            while j + 1 < n and not (text[j] == "*" and text[j + 1] == "/"):
                if text[j] != "\n":
                    out[j] = " "
                j += 1
            if j + 1 < n:
                out[j] = out[j + 1] = " "
                j += 2
            i = j
        elif text[i : i + 3] == '"""':
            j = i
            for k in range(3):
                out[j + k] = " "
            j += 3
            while j + 2 < n and text[j : j + 3] != '"""':
                if text[j] != "\n":
                    out[j] = " "
                j += 1
            if text[j : j + 3] == '"""':
                for k in range(3):
                    out[j + k] = " "
                j += 3
            i = j
        elif c == '"':
            j = i
            out[j] = " "
            j += 1
            while j < n and text[j] != '"' and text[j] != "\n":
                if text[j] == "\\" and j + 1 < n:
                    out[j] = out[j + 1] = " "
                    j += 2
                    continue
                out[j] = " "
                j += 1
            if j < n and text[j] == '"':
                out[j] = " "
                j += 1
            i = j
        elif c == "'":
            j = i
            out[j] = " "
            j += 1
            while j < n and text[j] != "'" and text[j] != "\n":
                if text[j] == "\\" and j + 1 < n:
                    out[j] = out[j + 1] = " "
                    j += 2
                    continue
                out[j] = " "
                j += 1
            if j < n and text[j] == "'":
                out[j] = " "
                j += 1
            i = j
        else:
            i += 1
    return "".join(out)


def code_loc(cleaned: str) -> int:
    """Count non-blank lines in an already-cleaned source string.

    Args:
        cleaned: Result of :func:`clean_source`.

    Returns:
        Number of lines with non-whitespace content.
    """
    return sum(1 for line in cleaned.splitlines() if line.strip())


# ---------------------------------------------------------------------------
# Function-span detection
# ---------------------------------------------------------------------------


def _find_signature_end(cleaned: str, paren_open_idx: int) -> int:
    """Return the index right after the parameter list's matching ``)``.

    Args:
        cleaned: Cleaned source.
        paren_open_idx: Index of the parameter list's opening ``(``.

    Returns:
        Index right after the matching ``)``.
    """
    depth = 1
    i = paren_open_idx + 1
    n = len(cleaned)
    while i < n and depth > 0:
        if cleaned[i] == "(":
            depth += 1
        elif cleaned[i] == ")":
            depth -= 1
        i += 1
    return i


def _classify_after_signature(cleaned: str, sig_end: int) -> tuple[str, int] | None:
    """Classify what follows a function signature: body, expression, or none.

    Args:
        cleaned: Cleaned source.
        sig_end: Index right after the parameter list.

    Returns:
        ``("body", brace_idx)``, ``("expr", eq_idx)``, ``("abstract", idx)``,
        or ``None`` if nothing recognisable was found within the lookahead
        window (treated the same as "abstract": not measured).
    """
    n = len(cleaned)
    limit = min(n, sig_end + 2000)
    j = sig_end
    while j < limit:
        c = cleaned[j]
        if c == "{":
            return ("body", j)
        if c == "=":
            return ("expr", j)
        if c == ";":
            return ("abstract", j)
        if cleaned[j : j + 3] == "fun" and (j == 0 or not (cleaned[j - 1].isalnum() or cleaned[j - 1] == "_")):
            return ("abstract", j)
        j += 1
    return None


def _matching_brace(cleaned: str, open_idx: int) -> int:
    """Return the index of the ``}`` matching the ``{`` at ``open_idx``.

    Args:
        cleaned: Cleaned source.
        open_idx: Index of the opening ``{``.

    Returns:
        Index of the matching ``}``, or ``len(cleaned) - 1`` if unmatched
        (malformed/truncated source -- defensive fallback).
    """
    depth = 0
    n = len(cleaned)
    i = open_idx
    while i < n:
        if cleaned[i] == "{":
            depth += 1
        elif cleaned[i] == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return n - 1


class FunctionSpan(NamedTuple):
    """A measured function body span."""

    name: str
    start_line: int  # 1-based, line of the `fun` keyword
    end_line: int  # 1-based, line of the closing `}`


def find_functions(cleaned: str) -> list[FunctionSpan]:
    """Find every measurable function body span in a cleaned source.

    Args:
        cleaned: Result of :func:`clean_source`.

    Returns:
        List of function spans (expression-bodied and abstract/interface
        declarations are not returned -- nothing to measure).
    """
    spans: list[FunctionSpan] = []
    for m in _RE_FUN.finditer(cleaned):
        name = m.group(1)
        paren_open_idx = m.end() - 1  # regex ends on the opening '('
        sig_end = _find_signature_end(cleaned, paren_open_idx)
        classification = _classify_after_signature(cleaned, sig_end)
        if classification is None or classification[0] != "body":
            continue
        _, brace_idx = classification
        close_idx = _matching_brace(cleaned, brace_idx)
        start_line = cleaned.count("\n", 0, m.start()) + 1
        end_line = cleaned.count("\n", 0, close_idx) + 1
        spans.append(FunctionSpan(name, start_line, end_line))
    return spans


# ---------------------------------------------------------------------------
# Per-file check
# ---------------------------------------------------------------------------


def check_files(files: list[Path], root: Path, allowlist: set[str]) -> tuple[list[Violation], list[SizeWarning]]:
    """Analyse files and return blocking violations and non-blocking warnings.

    Args:
        files: Files to analyse.
        root: Repo root.
        allowlist: Repo-relative paths tolerated up to 600 LOC.

    Returns:
        Tuple of (violations, warnings).
    """
    violations: list[Violation] = []
    warnings: list[SizeWarning] = []
    for f in files:
        try:
            rel = f.relative_to(root).as_posix()
        except ValueError:
            rel = str(f)
        try:
            text = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        cleaned = clean_source(text)
        loc = code_loc(cleaned)

        if rel in allowlist:
            if loc > FILE_LOC_ALLOWLIST_TOLERANCE:
                warnings.append(SizeWarning(rel, loc, FILE_LOC_ALLOWLIST_TOLERANCE))
            continue  # allowlisted files are also exempt from the function check

        if loc > FILE_LOC_LIMIT:
            violations.append(Violation(rel, "file", f.name, loc, FILE_LOC_LIMIT))

        for span in find_functions(cleaned):
            func_loc = span.end_line - span.start_line + 1
            if func_loc > FUNC_LOC_LIMIT:
                violations.append(Violation(rel, "function", span.name, func_loc, FUNC_LOC_LIMIT))

    return violations, warnings


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def _build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Check anti-monolith LOC thresholds (file/function) for Kotlin.")
    p.add_argument(
        "--paths",
        nargs="+",
        metavar="PATH",
        help="Directories/files to analyse (default: app/src)",
    )
    return p


def main() -> int:
    """Entry point.

    Returns:
        0 if no blocking violation, 1 otherwise.
    """
    args = _build_parser().parse_args()
    root = Path(__file__).resolve().parent.parent
    allowlist = load_allowlist(root)
    scan_paths = [Path(p) for p in args.paths] if args.paths else [root / "app" / "src"]
    files = collect_files(scan_paths)
    violations, warnings = check_files(files, root, allowlist)

    if warnings:
        print(f"WARNINGS (non-blocking) -- {len(warnings)} allowlisted file(s) exceeding {FILE_LOC_ALLOWLIST_TOLERANCE} LOC:")
        for w in warnings:
            print(f"  [WARN]  {w.path}  ({w.loc} LOC > {w.limit})")
        print()

    if violations:
        print(f"FAIL -- {len(violations)} violation(s) found:")
        for v in violations:
            print(f"  [FAIL]  {v.path}  |  {v.kind} '{v.name}'  ({v.loc} > {v.limit})")
        return 1

    print(f"OK -- {len(files)} file(s) analysed, no blocking violation. ({len(warnings)} warning(s))")
    return 0


if __name__ == "__main__":
    sys.exit(main())
