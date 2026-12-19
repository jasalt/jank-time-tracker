## General

- Atomic commits
- KISS
- Draft found upstream issues at docs/upstream-issues/<date>-<slug>/ with reproducible examples, checking bug trackers for related issues.

Refer general ClojureNative (a.k.a Jank) development context at [../AGENTS.md](../AGENTS.md).

## QT

- cljn-qt QT wrapper project (sibling checkout) is experimental, suggest improvements on it that would be worth it for general purpose wrapper library.

## Applying changes to the running app (default workflow)

Prefer `clojure_eval` tool when available, fallback to `brepl`.

The user runs the fixture app with `nix develop -c bb gui-dev`. Its nREPL port is in
`.nrepl-port`, so use `brepl -e '…'` from this directory. Apply changes to the
running app instead of asking for a restart:

1. **Pure functions, views, controller actions** (`jktt.view-model`,
   `jktt.tracker`, `jktt.qt/tracker-view`, …): reload the namespace. Handlers call
   functions through vars, so the change applies at once:
   `brepl -e "(require 'jktt.tracker :reload)"`.
   To show a view change, re-render:
   `brepl -e "(jktt.qt/refresh-view!)"`. Prefer this: it preserves the draft and controls.
2. **Anything captured when the contents were built** (`setup!`, the ctx, which
   functions handlers are given, new widgets or watches): reload, then replace the
   contents. The native window and fixture data survive, but local edits do not:
   `brepl -e "(require 'jktt.qt :reload) (jktt.qt/rebuild!)"`.
   Reload any changed dependencies too (e.g. `'jktt.confirm`), before `jktt.qt`.
3. **Only for native window changes**, use `(jktt.qt/rebuild! :new-window)`.
   This can move the window. `:window` is the persistent shell; `:owner` is the
   replaceable root that owns the controls and tasks.
4. **Ask the user to restart** only if nREPL no longer answers or the window is
   broken. Say why.

Don'ts:
- Don't `reset!` `jktt.qt/current`, `assoc` onto the live ctx, or rewire
  handlers by hand. Widgets created after the ctx belong in its `:parts` atom.
  See `docs/adr/2026-12-14-one-ctx-per-window.md`.
- Don't force a full re-render (e.g. resetting a mount's `:dirty`). The rows
  are a separate mount inside the main view's scroll area. Replacing that
  scroll area ends the rows mount, and the list stays empty until `rebuild!`.
- Don't call `QWidget::mapTo` between separate top-level widgets, such as the
  completer popup and the window. It segfaults the app.
- Don't click buttons that change the fixture data (Start/Stop, Delete,
  Continue) without saying so. If you did, offer
  `(jktt.gui-dev/reset-fixtures!)` followed by Refresh.

After a change, check the live app: the expected text, status
(`(:status @(:state @jktt.qt/current))`) and `@jktt.gui-dev/last-error`. Then
report what you verified there and what you didn't.

## Tests

- `bb tasks` lists aliases for the existing commands. Use `bb test:tools` for
  offline supervisor, HTTP and Kimai launcher tests. The `e2e:kimai:*` tasks
  change server data; only use them with a disposable fixture.

- For quick layout feedback after refreshing the live tracker, use
  `brepl -e "(require 'jktt.gui-checks) (jktt.gui-checks/check-tracker-layout!)"`.
  Check `:ok?`; this only tests the current width. Don't rebuild the AOT smoke
  binary after every small visual edit.
- For fast unit feedback use `bb test:warm` (alias `bb smoke:dev unit`).
  This runs all unit tests, including HTTP, without initializing the GUI. For a
  subset use the cold `bb test jktt.domain-test` form. Keep `bb test`
  as the clean pre-commit check; a reload can retain old state.
- For full GUI feedback run `bb smoke:dev`; `bb smoke:all` runs units
  then GUI in the same worker. Both summaries must pass. The first request for
  each suite pays its JIT cost, even if the other suite is already warm.
  No human startup, terminal session or visible fixture is needed. Allow at least
  320 seconds for a cold run (usually about two minutes), plus queue time if
  another run is active. Check its exit code and `assertions:` summary.
  - The first call starts a private offscreen JIT under `target/smoke-dev/`.
    Calls serialize and share the JIT and HTTP echo server. Each GUI run uses fresh data.
    It exits after 15 minutes idle and recycles before another run at 4 GiB RSS.
    Don't stop it after each edit.
  - Check the footer for warm reuse, reloaded namespaces or a cold start.
    Existing unit tests, GUI checks/scenario and selected application namespaces
    (see `reload-order` in `run-smoke-dev.clj`) reload in place. Unsupported edits and
    native header changes trigger a cold start. Failed runs are not retried;
    the next invocation starts a fresh worker.
  - `bb smoke:dev status` checks without starting; `stop` releases memory;
    `restart` forces a cold run. Use `restart` after changing external libraries
    or if you suspect stale state. See `target/smoke-dev/runner.log` for runner
    failures. Never point the smoke scenario at the visible app's nREPL.
  - After runner or echo fixture changes run `bb test/smoke_dev_test.bb` for
    isolated lifecycle and HTTP framing tests (no Qt or JIT startup). Check
    `nix develop -c bb test/smoke_dev_test.bb` too if the pinned Babashka
    version differs from the one on PATH.
- Before committing, run `bb test` (headless unit tests). Neither smoke
  runner is a required pre-commit step.
- Run the full AOT smoke test (`bb smoke`, including `OPT=0` variants) only
  on explicit request or when there is a concrete, high-risk AOT issue the JIT
  runner cannot verify. Examples: a linker or toolchain change affecting the
  compiled GUI, a suspected optimization-only failure, or final release validation
  of the AOT build. Before running it unprompted, state the specific risk and why
  `bb smoke:dev` is insufficient. Routine commits, UI edits and native interop
  changes alone do not qualify. Two intentional `threw` lines are expected.
