## General
- Atomic commits
- KISS
- Draft found upstream issues at docs/upstream-issues.md with reproducible examples, checking bug trackers for related issues.


## ClojureNative (a.k.a Jank)

- ClojureNative was formerly known as Jank https://jank-lang.org/blog/2026-12-11-clojurenative/

- Documentation https://book.jank-lang.org/
  - https://book.jank-lang.org/differences-from-clojure.html
  - https://book.jank-lang.org/differences-from-cpp.html
  - https://book.jank-lang.org/cpp-interop/index.html
- Upstream repository https://github.com/clojurenative/clojurenative (sibling checkout)

## QT

- cljn-qt QT wrapper project (sibling checkout) is experimental, suggest improvements on it that would be worth it for general purpose wrapper library.

## Applying changes to the running app (default workflow)

The user runs the fixture app with `devenv shell -- gui-dev`. Its nREPL port is in
`.nrepl-port`, so use `brepl -e '…'` from this directory. Apply changes to the
running app instead of asking for a restart:

1. **Pure functions, views, controller actions** (`jktt.view-model`,
   `jktt.tracker`, `jktt.qt/tracker-view`, …): reload the namespace. Handlers call
   functions through vars, so the change applies at once:
   `brepl -e "(require 'jktt.tracker :reload)"`.
   To show a view change, re-render:
   `brepl -e "(cljn-qt.core/gui #(jktt.qt/render! @jktt.qt/current))"`.
2. **Anything captured when the window was built** (`setup!`, the ctx, which
   functions handlers are given, new widgets or watches): reload, then replace the
   window. The fixture data survives:
   `brepl -e "(require 'jktt.qt :reload) (jktt.qt/rebuild!)"`.
   Reload any changed dependencies too (e.g. `'jktt.confirm`), before `jktt.qt`.
3. **Ask the user to restart** only if nREPL no longer answers or the window is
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

- `./run-tests`: unit tests, headless.
- `./run-smoke`: GUI scenario on the fake backend. Two intentional `threw` lines
  are expected.

Run both before committing.
