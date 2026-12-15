## General

- Atomic commits
- KISS
- Draft found upstream issues at docs/upstream-issues/<date>-<slug>/ with reproducible examples, checking bug trackers for related issues.

Refer general ClojureNative (a.k.a Jank) development context at [../AGENTS.md](../AGENTS.md).

## QT

- cljn-qt QT wrapper project (sibling checkout) is experimental, suggest improvements on it that would be worth it for general purpose wrapper library.

## Applying changes to the running app (default workflow)

Prefer `clojure_eval` tool when available, fallback to `brepl`.

The user runs the fixture app with `devenv shell -- gui-dev`. Its nREPL port is in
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
  and the statistics page are moved into scroll areas natively, outside the tree.
- Don't call `QWidget::mapTo` between separate top-level widgets, such as the
  completer popup and the window. It segfaults the app.
- Don't click buttons that change the fixture data (Start/Stop, Delete,
  Continue) without saying so. If you did, offer
  `(jktt.gui-dev/reset-fixtures!)` followed by Refresh.

After a change, check the live app: the expected text, status
(`(:status @(:state @jktt.qt/current))`) and `@jktt.gui-dev/last-error`. Then
report what you verified there and what you didn't.

## Tests

- For quick layout feedback after refreshing the live tracker, use
  `brepl -e "(require 'jktt.gui-checks) (jktt.gui-checks/check-tracker-layout!)"`.
  Check `:ok?`; this only tests the current width. Don't rebuild the AOT smoke
  binary after every small visual edit.
- For full GUI feedback during development, run `./run-smoke-dev` directly.
  No human startup, terminal session or visible fixture is needed. Allow at least
  320 seconds for a cold run (usually about two minutes), plus queue time if
  another run is active. Check its exit code and `assertions:` summary.
  - The first call starts a private offscreen JIT under `target/smoke-dev/`.
    Calls serialize, reuse the process, and run the whole scenario with fresh data.
    It exits after 15 minutes idle and recycles before another run at 4 GiB RSS.
    Don't stop it after each edit.
  - Changes to `src/jktt/qt.jank` reload the view namespace; changes to
    `test/jktt/{gui_checks,qt_smoke_test}.jank` reload checks and tests. Other
    source or native header changes trigger a cold start. A failed run is not
    retried silently; the next invocation starts a fresh worker.
  - `./run-smoke-dev status` checks without starting; `stop` releases memory;
    `restart` forces a cold run. Use `restart` after changing external libraries
    or if you suspect stale state. See `target/smoke-dev/runner.log` for runner
    failures. Never point the smoke scenario at the visible app's nREPL.
  - After changes to the runner itself, also run `python3 test/smoke_dev_test.py`
    for the isolated lifecycle tests (no Qt or JIT startup).
- `./run-tests`: unit tests, headless.
- `./run-smoke`: GUI scenario on the fake backend. Two intentional `threw` lines
  are expected.

Run `./run-tests` and the default `./run-smoke` before committing.
