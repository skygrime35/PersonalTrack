"""Shared utilities for the quality checkers (``scripts/check_*.py``).

DELIBERATELY parameterized: the checkers (``check_file_size``,
``check_no_todos``, ``check_no_stubs``) have exclusions that genuinely
DIVERGE (e.g. ``check_no_todos`` also excludes ``build/`` and self-excludes;
``check_file_size`` excludes ``.d.ts``-style suffixes that do not apply to
Kotlin). This module therefore only factors the file filtering/collection
PATTERN, never a single shared constant. Each script keeps defining its own
``EXCLUDED_DIR_PARTS``/``EXCLUDED_FILENAMES``/``EXCLUDED_SUFFIXES`` and
passes them in as parameters.
"""

from __future__ import annotations

from pathlib import Path


def is_excluded(path: Path, excluded_parts: tuple[str, ...]) -> bool:
    """Report whether a path sits under an excluded directory component.

    Args:
        path: Path to test.
        excluded_parts: Excluding path components (e.g. ``"build"``).

    Returns:
        True if any component of ``path`` is in ``excluded_parts``.
    """
    return any(part in excluded_parts for part in path.parts)


def collect_files(
    paths: list[Path],
    extensions: tuple[str, ...],
    *,
    excluded_parts: tuple[str, ...],
    excluded_filenames: tuple[str, ...] = (),
    excluded_suffixes: tuple[str, ...] = (),
    self_path: Path | None = None,
) -> list[Path]:
    """Recursively collect eligible files under one or more root paths.

    Args:
        paths: Root directories or files.
        extensions: Accepted extensions (e.g. ``(".kt", ".kts")``).
        excluded_parts: Excluding path components (e.g. ``"build"``).
        excluded_filenames: Excluded basenames (e.g. ``"TODO.md"``).
        excluded_suffixes: Excluded filename suffixes (e.g. ``".g.kt"``).
        self_path: Absolute path of the calling script, self-excluded when
            given (a checker scanning its own source would otherwise flag
            its own markers/patterns).

    Returns:
        List of eligible files (not deduplicated, in traversal order of
        ``paths`` then ``extensions``).
    """

    def _skip(f: Path) -> bool:
        if self_path is not None and f.resolve() == self_path:
            return True
        if excluded_filenames and f.name in excluded_filenames:
            return True
        if excluded_suffixes and any(f.name.endswith(s) for s in excluded_suffixes):
            return True
        return is_excluded(f, excluded_parts)

    result: list[Path] = []
    for p in paths:
        if p.is_file():
            if p.suffix in extensions and not _skip(p):
                result.append(p)
        elif p.is_dir():
            for ext in extensions:
                for f in p.rglob(f"*{ext}"):
                    if not _skip(f):
                        result.append(f)
    return result
