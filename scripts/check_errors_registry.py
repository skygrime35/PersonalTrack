"""Check consistency of the error registry ``AGENTS/errors/``.

Rule (``AGENTS/errors/README.md``): every entry must carry a minimal YAML
frontmatter (no PyYAML dependency -- deliberately simple ``key: value``
parsing, the template only has scalar values), a normalized filename, the
7 required template headings, and be referenced in ``README.md``'s index.
No emoji is tolerated anywhere under ``AGENTS/errors/`` (project-wide
guardrail, see ``AGENTS.md``).

If ``AGENTS/errors/`` does not exist yet, this check passes trivially (it
is created by a separate concern; this script must keep working once it
appears).

Usage:
    python3 scripts/check_errors_registry.py

Exit 0 if OK (no violation), 1 otherwise.
"""

from __future__ import annotations

import re
import sys
from datetime import date
from pathlib import Path
from typing import NamedTuple

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

DOMAINS: tuple[str, ...] = ("app", "map", "recording", "data", "tooling", "deploy")
STATUSES: tuple[str, ...] = ("fixed", "worked-around", "open", "recurrent")
FRONTMATTER_KEYS: tuple[str, ...] = (
    "symptom",
    "domain",
    "status",
    "first_seen",
    "last_seen",
)
REQUIRED_TITLES: tuple[str, ...] = (
    "## Symptom",
    "## Location",
    "## Why it matters",
    "## Attempts",
    "## Fix",
    "## Recurrences",
    "## Links",
)

_RE_FILENAME = re.compile(r"^\d{4}-\d{2}-\d{2}-[a-z0-9]+(-[a-z0-9]+)*\.md$")

# Common emoji Unicode ranges (emoticons/symbols/pictographs/transport/flags).
# Deliberately excludes arrows (U+2190-21FF, e.g. "->") and misc symbols
# (U+2600-27BF, e.g. section sign) -- those are ordinary typography in this
# documentation, not emoji.
_RE_EMOJI = re.compile("[\U0001f300-\U0001faff\U0001f1e6-\U0001f1ff\U0000fe0f]")


class Violation(NamedTuple):
    """One detected violation, ready to print."""

    path: str
    message: str


# ---------------------------------------------------------------------------
# Frontmatter
# ---------------------------------------------------------------------------


def parse_frontmatter(text: str) -> dict[str, str] | None:
    """Extract the minimal YAML frontmatter (``key: value``) of a file.

    Args:
        text: Full file content.

    Returns:
        Dict of key -> value if a ``---``-delimited frontmatter is found at
        the top of the file, ``None`` otherwise.
    """
    lines = text.splitlines()
    if not lines or lines[0].strip() != "---":
        return None
    end_index = None
    for i in range(1, len(lines)):
        if lines[i].strip() == "---":
            end_index = i
            break
    if end_index is None:
        return None

    result: dict[str, str] = {}
    for line in lines[1:end_index]:
        if not line.strip() or ":" not in line:
            continue
        key, _, value = line.partition(":")
        result[key.strip()] = value.strip().strip('"').strip("'")
    return result


def _is_valid_iso_date(value: str) -> bool:
    """Report whether ``value`` is a valid ISO ``YYYY-MM-DD`` date."""
    try:
        date.fromisoformat(value)
    except ValueError:
        return False
    return True


# ---------------------------------------------------------------------------
# Per-entry checks
# ---------------------------------------------------------------------------


def check_frontmatter(path: Path, folder_domain: str) -> list[Violation]:
    """Check an entry's frontmatter.

    Args:
        path: Entry path.
        folder_domain: Parent folder name (expected domain).

    Returns:
        List of detected violations.
    """
    violations: list[Violation] = []
    text = path.read_text(encoding="utf-8")
    frontmatter = parse_frontmatter(text)
    path_str = str(path)

    if frontmatter is None:
        violations.append(Violation(path_str, "missing or malformed YAML frontmatter (--- ... ---)"))
        return violations

    missing = [k for k in FRONTMATTER_KEYS if k not in frontmatter]
    extra = [k for k in frontmatter if k not in FRONTMATTER_KEYS]
    if missing:
        violations.append(Violation(path_str, f"missing frontmatter key(s): {', '.join(missing)}"))
    if extra:
        violations.append(Violation(path_str, f"unexpected frontmatter key(s): {', '.join(extra)}"))

    domain = frontmatter.get("domain")
    if domain is not None:
        if domain not in DOMAINS:
            violations.append(Violation(path_str, f"domain '{domain}' not in allowed list {DOMAINS}"))
        elif domain != folder_domain:
            violations.append(Violation(path_str, f"frontmatter domain '{domain}' != parent folder '{folder_domain}'"))

    status = frontmatter.get("status")
    if status is not None and status not in STATUSES:
        violations.append(Violation(path_str, f"status '{status}' not in allowed list {STATUSES}"))

    for date_key in ("first_seen", "last_seen"):
        value = frontmatter.get(date_key)
        if value is not None and not _is_valid_iso_date(value):
            violations.append(Violation(path_str, f"'{date_key}'='{value}' is not a valid ISO YYYY-MM-DD date"))

    return violations


def check_filename(path: Path) -> list[Violation]:
    """Check that the filename follows ``YYYY-MM-DD-slug.md``."""
    if _RE_FILENAME.match(path.name):
        return []
    return [Violation(str(path), f"filename '{path.name}' does not match ^YYYY-MM-DD-slug.md$")]


def check_titles(path: Path) -> list[Violation]:
    """Check the presence of the 7 required template headings."""
    text = path.read_text(encoding="utf-8")
    missing = [title for title in REQUIRED_TITLES if title not in text]
    if not missing:
        return []
    return [Violation(str(path), f"missing template heading(s): {', '.join(missing)}")]


def check_indexed(path: Path, errors_root: Path, readme_text: str) -> list[Violation]:
    """Check that the entry is referenced in ``README.md``'s index."""
    relative = path.relative_to(errors_root).as_posix()
    if relative in readme_text:
        return []
    return [Violation(str(path), f"entry not referenced in AGENTS/errors/README.md's index ('{relative}')")]


def check_no_emoji(path: Path) -> list[Violation]:
    """Check the absence of emoji in the file."""
    text = path.read_text(encoding="utf-8")
    if not _RE_EMOJI.search(text):
        return []
    return [Violation(str(path), "emoji found (forbidden in all documentation)")]


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def collect_entries(errors_root: Path) -> list[Path]:
    """Collect ``AGENTS/errors/<domain>/*.md`` entries."""
    entries: list[Path] = []
    for domain in DOMAINS:
        domain_dir = errors_root / domain
        if domain_dir.is_dir():
            entries.extend(sorted(domain_dir.glob("*.md")))
    return entries


def check_entry(path: Path, errors_root: Path, readme_text: str) -> list[Violation]:
    """Apply every check to one entry."""
    violations: list[Violation] = []
    violations.extend(check_frontmatter(path, path.parent.name))
    violations.extend(check_filename(path))
    violations.extend(check_titles(path))
    violations.extend(check_indexed(path, errors_root, readme_text))
    violations.extend(check_no_emoji(path))
    return violations


def main() -> int:
    """Entry point.

    Returns:
        0 if no violation, 1 otherwise.
    """
    root = Path(__file__).resolve().parent.parent
    errors_root = root / "AGENTS" / "errors"
    readme_path = errors_root / "README.md"

    if not errors_root.is_dir():
        print("OK -- AGENTS/errors/ absent, nothing to check.")
        return 0

    readme_text = readme_path.read_text(encoding="utf-8") if readme_path.is_file() else ""

    all_violations: list[Violation] = []
    for entry in collect_entries(errors_root):
        all_violations.extend(check_entry(entry, errors_root, readme_text))

    # Emoji: also checked on README.md itself (not a domain entry).
    if readme_path.is_file():
        all_violations.extend(check_no_emoji(readme_path))

    if all_violations:
        print(f"FAIL -- {len(all_violations)} violation(s) found:")
        for v in all_violations:
            print(f"  [FAIL]  {v.path}: {v.message}")
        return 1

    entry_count = len(collect_entries(errors_root))
    print(f"OK -- {entry_count} entry(ies) checked, AGENTS/errors/ registry consistent.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
