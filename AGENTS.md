# Kafe TV: guide for AI assistants

Read and strictly follow these two files before making any code changes or Git operations:
1. [CLAUDE.md](CLAUDE.md) — Core architecture, TV brand quirks, build rules, and safety constraints.
2. [.agent/rules/git-workflow.md](.agent/rules/git-workflow.md) — Mandatory Conventional Commits, branch naming, and pre-push checks.

**Branch naming (mandatory):** Every branch MUST be in **English** using `<type>/<short-kebab-case-name>` (`feat/`, `fix/`, `refactor/`, `style/`, `chore/`, `docs/`, `perf/`, `test/`). Before committing or pushing, check `git branch --show-current`; if the current branch was auto-created (e.g., worktree `snake_case` or Portuguese), rename it with `git branch -m <type>/<short-english-name>` first.

Most people ask in plain words, like "Install Kafe TV on my TV at 192.168.1.50. I live in Lisbon.", and don't know what a terminal is: explain each step simply, and ask before anything that changes their TV or computer.

