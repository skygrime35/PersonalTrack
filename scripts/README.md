# scripts/

Stdlib-only Python quality checkers, wired into `.pre-commit-config.yaml` as
local hooks. Each script is runnable standalone; each prints `OK -- ...` on
success or `FAIL -- ...` with one finding per line on failure, and exits
0/1 accordingly.

| Script | Checks |
| --- | --- |
| `check_no_todos.py` | No `TODO`/`FIXME`/`XXX`/`HACK`/`OPTIMIZE`/`REVIEW` markers (uppercase, word-boundary) in `.kt`/`.kts`/`.py`/`.sh`. Exempt: `TODO §N` references and `TODO.md` itself. |
| `check_no_stubs.py` | No unimplemented Kotlin stubs (`TODO(...)`, `throw NotImplementedError`, `throw UnsupportedOperationException("not implemented"\|"TODO")`, expression-body `= TODO(...)`) in `app/src/main` and `app/src/test`. |
| `check_file_size.py` | Anti-monolith LOC thresholds: file <= 400 LOC, function <= 75 LOC. See `monolith_allowlist.txt` for tolerated legacy files (600 LOC tolerance, function check exempt; a file already over 600 carries `max=N` and fails if it grows past N). |
| `check_errors_registry.py` | Consistency of `AGENTS/errors/` entries: frontmatter, filename, required headings, README index, no emoji. No-ops if `AGENTS/errors/` does not exist yet. |
| `check_no_emoji.py` | No emoji in `*.md` docs, `app/src/main/res/values*/strings.xml`, `app/src/main/**/*.kt` or `*.gradle.kts`. Not scanned: tests (waypoint emoji are test data), commit messages. |
| `_check_common.py` | Shared file-collection helper, not a standalone check. |

Run any check directly, e.g.:

```bash
python3 scripts/check_file_size.py
python3 scripts/check_no_todos.py --paths app/src/main/kotlin/com/personaltrack/map
```

Run every hook against the whole repo:

```bash
pre-commit run --all-files
```

`monolith_allowlist.txt` is debt-tracking, not a permanent exemption --
files listed there are candidates for the anti-monolith backlog entry in
`TODO.md`.
