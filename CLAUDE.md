# PersonalTrack

@AGENTS.md

Hierarchy: `AGENTS.md` is the cross-cutting source of truth for every AI agent (agent
behaviour, absolute guardrails, conventions, branches, verified commands). `AGENTS/*.md`
holds the detailed knowledge loaded on demand — `AGENTS/ARCHITECTURE.md` (living
architecture plus the map of every `AGENTS/*.md`), `AGENTS/COMMANDS.md` (full command
reference), `AGENTS/DEPLOYMENT.md` (develop/main pipeline and host infrastructure),
`AGENTS/PRE_MAIN_MERGE_CHECKLIST.md` (gate before promoting to production),
`AGENTS/GLOSSARY.md` (domain vocabulary), `AGENTS/adr/` (decisions), `AGENTS/errors/`
(fixed-error registry).

Two documentation folders: `AGENTS/` (agentic knowledge — critical, exact at all times) and
`DOCS/` (product/project notes — ideas and analyses, maintained but lower priority). Debt
register: `TODO.md` at the root. Detail in `AGENTS.md` § Documentation structure.

Convention: documentation is updated in the same commit as the code that obsoletes it.
