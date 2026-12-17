# One ctx per window, a window-owned ticker, and `rebuild!`

- Status: accepted
- Date: 2026-12-14
- Code: `src/jktt/qt.jank` (`setup!`, `part`, `start-clock!`, `close!`, `rebuild!`)

## Update 2026-12-15: one ctx per content root

The ownership boundary is now the replaceable `:owner` widget inside a persistent
`:window`. Each content root still has one ctx, including its own timer, handlers
and tasks. `refresh-view!` renders in place. `rebuild!` replaces the root and ctx
without closing the native window, so the compositor doesn't place it again.
Only `(rebuild! :new-window)` replaces the native window as described below.

## Context

The Qt tracker keeps everything a window needs in a map, the *ctx*:
- the service;
- the state atom;
- the owner window;
- the mounted views;
- the completer;
- the statistics page.

The view functions and signal handlers close over the ctx. `jktt.qt/current`
holds the ctx for the REPL and the tests.

Before this change, `setup!` built the ctx in stages with `assoc`.

| Stage | What was added | Who captured it |
|---|---|---|
| 1 | Base ctx from `t/tracker` | The view functions and their button handlers |
| 2 | `:mount`, `:rows`, `:stats` | The render watch, through `render!` |
| 3 | `:completion` | `current`, and the tick loop |

These were three different maps. The ticker was a self-rescheduling
`qt/later!` loop. It kept going only while `(identical? ctx @current)` was true.

Patching the running `gui-dev` instance over nREPL on 2026-12-13 showed three
problems:

1. **The ticker stopped.** To give the window new behaviour, the session put a
   modified ctx into `current`. The tick loop saw a different ctx and ended
   silently. The clock then advanced only when something else made the window
   render, such as toggling Billable.
2. **Stop ignored the new confirmation.** The reloaded `toggle!` was correct.
   Called with the confirmation attached, it asked. But the Stop button in the
   existing window still went through a ctx without `:confirm-stop!`. Because
   the ctx existed in several copies, a live fix had to find and update each
   one. The session didn't manage it, and didn't find out which copy was left.
3. **A forced full re-render failed with a native error.** The window had to
   be restarted. The most likely cause is that the recent entries list is
   moved into the scroll area with `setWidget`, outside the declarative tree.
   A full re-render destroys the scroll area, and the entries list with it,
   while the rows mount still refers to it. This was not verified.

None of these affect a normal start, which the smoke test covers. They
appear once a running window is changed after it was built. That is the
normal way of working in `gui-dev`.

Code reloading itself was never the problem. Handlers call functions through
vars, so a reloaded `toggle!` or `clock!` takes effect at once. What went stale
was **data captured in closures**: the ctx maps, and the ctx identity the
ticker depended on.

## Decision

1. **One ctx per window, complete before anything captures it.** `setup!`
   creates the ctx once, including `:confirm-stop!` and a `:parts` atom. Every
   view, handler, watch and timer gets this same map. Widgets created after
   the ctx go into `:parts`:
   - `:mount` and `:rows`;
   - `:stats`;
   - `:completion`;
   - `:clock`.

   Code reads them with `(part ctx k)`. `current` is set once per window and is
   never replaced while that window lives.
2. **The ticker is a `QTimer` that is a child of the window.** It fires every
   second and calls the `clock!` var. Qt stops it when the window is destroyed.
   Changing `current` or reloading code can't stop it, and a reloaded `clock!`
   is used on the next tick.
3. **`jktt.qt/rebuild!` replaces the window.** It runs `close!` on the old
   window, which removes its watches and destroys it. It then runs `setup!`
   again with the same service and options. In `gui-dev`, the fixture data
   lives in the service, so it survives. The new window reloads the
   snapshot, and the form follows the running timer as on a normal start.
   This is the supported way to apply changes to:
   - `setup!` or the ctx;
   - which functions handlers are given;
   - anything else captured at build time.

   It also takes the same path as a normal start, which the smoke test covers.

Live redefinition of view functions and controller actions, followed by
`render!`, keeps working as before for small edits.

## Consequences

- To patch live, reload the namespace. If the change concerns what was
  captured at build time, call `rebuild!`. The README says this, and says not
  to `reset!` `current`.
- After a rebuild, unsaved form edits are lost: the form reloads from the
  running timer. In the fixture app that's acceptable.
- Code that reads the parts changed from `(:rows ctx)` to `(part ctx :rows)`.
  This affected the smoke test and `jktt.automation`.
- New smoke checks:
  - The ticker advances on its own when the clock moves, with no input. With
    the timer start commented out, this check fails.
  - `rebuild!` checks:
    - the old window is destroyed;
    - the running timer is shown in the new window;
    - the new window's ticker runs;
    - Stop with edits still asks.

## Considered and not done

- **Putting the recent entries list in the main view's tree** instead of
  moving it with `setWidget`. cljn-qt's declarative UI has no way to set a
  `QScrollArea`'s child widget, so the move is still needed. The statistics
  page does the same. The risk is limited to full re-renders that replace the
  scroll area. With `rebuild!` there is no reason to force one. If cljn-qt
  gains scroll-area children, revisit this.

  **Update 2026-12-17:** cljn-qt now places children in scroll areas,
  stacks and tabs, and ends a mount when its parent is destroyed. The rows
  are mounted straight into the scroll area, with no `setWidget`. A full
  re-render now ends the rows mount cleanly instead of leaving it pointing
  at a deleted widget, but the list is still lost until `rebuild!`.

  The rows mount watches `[state rows-input]` directly. Buttons install
  their icons with `:on-create`, so `render!` no longer tracks `:rows-shown`
  or scans the rows for new buttons. `refresh-view!` still renders both
  mounts explicitly when only the view code changes.
- **Keeping the ctx in an atom and calling `@ctx` in every handler.** This
  would also make patching possible. But every function would then take an
  atom, and live patching could keep changing the ctx's shape. A fixed ctx
  with one mutable slot for the parts that really appear later is simpler.
- **Re-checking `identical?` in the tick loop and restarting it from
  `render!`.** This would only patch the symptom. A timer whose life is tied
  to the window removes the problem.
