---
name: verify
description: Run the full quality gate (ktlint, detekt, unit tests, accessibility lint, debug assemble) for Jellyboost, fix any failures, and mark the tree as freshly verified. Use before every commit, or whenever asked to "verify", "check the build", or confirm the code is green.
---

# /verify

Run the project's full quality gate from the repo root and get it fully green before
declaring the task done.

## Steps

1. From the repo root, run:

   ```bash
   gradlew-remote ktlintCheck detekt testDebugUnitTest :app:lintPlayDebug :app:lintOssDebug assemblePlayDebug assembleOssDebug assembleFullDebug :app:checkDistributionClasspaths
   ```

   Three distribution flavors (DECISIONS 2026-12-14, 2026-12-16): `play` gets the full quality
   set (it is the flavor device walks use, and the one with Cast), `oss` is compiled,
   unit-tested, linted and classpath-gated, `full` is compiled, unit-tested and classpath-gated
   (not linted: it compiles only directories `play` and `oss` already lint). `testDebugUnitTest`
   is an alias on the flavored modules (`:app`, `:player`) for every flavor's debug unit tests —
   never replace it with a per-flavor name alone, or the unflavored modules drop out.
   `:app:checkDistributionClasspaths` fails if an `oss` runtime classpath holds any
   `com.google.android.gms` / `com.google.firebase` artifact, if a `play` one reaches an
   acquisition module (`:feature:discover`), or if a `full` one lacks either; fix the
   dependency (`playImplementation` / `ossImplementation` / `fullImplementation`), never the
   check.

   Judge the result ONLY by the explicit `BUILD SUCCESSFUL` / `BUILD FAILED` line in the
   command's own output — never by a wrapper's exit code or a task notification (both have
   reported success for failed runs; don't pipe through `tail -N`, which can clip the verdict).

   Then run the audit-derived guardrail scripts (each sub-second, all must pass):

   ```bash
   python3 scripts/check_docs.py && python3 scripts/check_identifiers.py && \
   python3 scripts/check_patterns.py && python3 scripts/check_redaction.py && \
   python3 scripts/check_a11y_scaffolding.py && python3 scripts/check_build_entrypoint.py && \
   python3 scripts/check_schema_export.py && python3 scripts/check_stock_compat.py
   ```

   `check_stock_compat.py` is the stock-Jellyfin gate (governance rule 7): a `Jellyboost/`
   route outside the seam package, a UI-layer import of the seam, or a route area with no
   `*StockServerTest.kt` fails it. Fix by routing the call through a capability-gated
   repository and writing the stock-server test — the script has no allowlist.

   `check_patterns.py` is a ratchet: if it flags a file you changed, fix the code rather
   than updating the baseline; a baseline update is allowed only as a deliberate, explained
   act in the same commit. `check_identifiers.py` failing means a personal/infrastructure
   identifier is in the tree — remove it, never work around the check.
   `check_a11y_scaffolding.py` fails when a module draws `@Composable` screens with no
   instrumented accessibility test and no entry in `scripts/a11y-scaffolding-allowlist.json`
   (accessibility audit 2026-08-05, CR-7). Prefer writing the test; allowlisting is a
   deliberate act that costs a sentence of justification, and the script fails on a *stale*
   entry too, so the list cannot quietly become a graveyard.

2. If any task fails:
   - Read the failure output carefully (ktlint formatting, detekt findings, test
     failures, lint errors, or compile errors).
   - **Fix the code.** Never weaken, delete, disable, or `@Ignore` a test just to make
     it pass.
   - If a test is genuinely wrong (asserts behavior that contradicts `docs/PLAN.md`, or
     was written against a since-changed requirement), **stop and run `/diverge` first**
     to log the discrepancy before changing or removing the test. Only then adjust it.
   - Re-run the full command above (every task) after fixing — don't assume a fix
     for one task didn't affect another.

3. Repeat until `ktlintCheck`, `detekt`, `testDebugUnitTest`, both `:app:lint*Debug`, all three
   `assemble*Debug` and `:app:checkDistributionClasspaths` are all green in the same run.

4. On success, mark the tree as verified:

   ```bash
   mkdir -p .claude/state && touch .claude/state/last-verify && rm -f .claude/state/verify-stale
   ```

5. Report a one-line summary, e.g.:
   `verify: green (ktlint 0, detekt 0 findings, tests 42/42 passed, lint 0 errors, assemble play+oss+full OK, oss GMS-free)`
   or, if you had to fix things along the way, a one-line summary of what failed and was
   fixed before going green.

## Notes

- **`gradlew-remote` is the project's Gradle entry point.** It sets the build environment
  itself (no `source "../env.sh"` needed — and it resolves correctly from a worktree, where
  that relative path never did), runs the build on the configured build host when one is
  reachable, and falls back to the local `./gradlew` otherwise; device-bound tasks always
  run locally. It never prints anything resembling a build verdict, so judge the run by
  Gradle's own `BUILD SUCCESSFUL` / `BUILD FAILED` line exactly as before. If the command
  is not on PATH, this machine hasn't been set up — see the setup notes beside `env.sh`.
  Never substitute a bare `./gradlew` to route around a wrapper failure: that silently
  skips the environment setup.
- **`:app:lintPlayDebug` is the accessibility gate** (accessibility audit 2026-08-05, CR-7).
  Severities live in `config/lint/lint.xml`, one file for all 17 modules: the a11y checks
  are errors, the four issue families the project has never enforced are warnings, and an
  unknown issue id is an error so the list cannot rot silently. `:app` and not the
  whole-project lint — `checkDependencies = true` makes the app's run cover every
  library in one analysis pass (~80s cold, ~2s when nothing changed). `:app:lintOssDebug`
  re-analyses the `oss` source sets of `:app` and `:player`.
- The **instrumented** accessibility suite (`*/src/androidTest`) is *not* part of this
  gate — it needs a connected device. Run it at milestone DoD instead:
  `gradlew-remote connectedDebugAndroidTest connectedPlayDebugAndroidTest` (the first name
  matches the unflavored modules, the second `:app` and `:player`; wake the tablet's screen
  first; the wrapper runs device-bound tasks locally).

- This is what the `pre-commit-gate.sh` hook checks for before allowing `git commit`, and
  what `session-start.sh` reports as stale/fresh at the start of a session. Running this
  skill is the only way to clear `.claude/state/verify-stale` and refresh
  `.claude/state/last-verify`.
- Do not touch `.claude/state/last-verify`/`verify-stale` by hand except via the commands
  above — they are gitignored state markers, not artifacts to edit.
