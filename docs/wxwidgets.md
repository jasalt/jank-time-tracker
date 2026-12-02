# Plan: a wxWidgets desktop tracker (`jktt-wx`)

Draft. The goal is a second desktop UI built on a new glimmer backend,
`../jankyard/glimmer-wxwidgets`. It reuses glimmer, `jktt.app` and
`jktt.view-model` unchanged.

## Findings so far

- wxWidgets 3.2.11 is in the pinned nixpkgs (`pkgs.wxwidgets_3_2`) and is
  available from the binary cache. Fedora has `wxGTK-devel` 3.2.9.
- A JIT prototype ran under devenv with `xvfb-run` and the `wx-config` flags.
  It covered: the wx headers parse, a frame and sizer are created from C++,
  `FindWindow` works from jank, and a callback queued with `CallAfter` ran and
  quit `MainLoop`.
- As with Qt, wx can't take jank fns directly: `CallAfter`/`Bind` with a jank
  fn fails to instantiate. Lambdas that wrap jank fns belong in `bridge.hpp`.
- The GTK port has no Qt-style `offscreen` platform, so headless tests run
  under Xvfb (`xvfb-run`).

## 1. `glimmer-wxwidgets` (in jankyard)

Same layout and contract as glimmer-qt, so the two stay easy to compare:

```
src/glimmer_wxwidgets/bridge.hpp       wxApp subclass, guard, lambdas, downcasts
src/glimmer_wxwidgets/widget.jank      tag registry: ctor, props, events
src/glimmer_wxwidgets/core.jank        backend map, run-lifecycle, later!, quit!
src/glimmer_wxwidgets/automation.jank  same fns as glimmer-qt.automation
examples/  counter, hello, todo        ported from glimmer-qt
test/      smoke_test.jank             port of glimmer-qt's smoke test
build.sh, run, run-tests (xvfb-run), README.md, LICENSE
```

How each tag maps to a wx widget:

| Tag | wx | Notes |
|---|---|---|
| `:vbox` `:hbox` | `wxPanel` + `wxBoxSizer` | `:padding` is a border around the inner sizer |
| `:scroll` | `wxScrolledWindow` + vertical sizer | `FitInside()` after child changes |
| `:label` | `wxStaticText` | `:wrap` calls `Wrap()` on resize |
| `:button` | `wxButton` | `:highlighted` uses `SetDefault()` |
| `:entry` | `wxTextCtrl` with `wxTE_PROCESS_ENTER` | renders use `ChangeValue` (emits no event) |
| `:check` | `wxCheckBox` | `SetValue` emits no event |
| `:slider` / `:progress` | `wxSlider` / `wxGauge` | wxGauge has no minimum, so the value is offset |
| `:combo` | `wxChoice` | `wxEVT_CHOICE` fires only for user choices |
| `:spacer` | sizer stretch item | |

Differences from Qt that the design has to handle:

- **Parenting.** A wx window needs its parent when it is created. Widgets are
  created under a hidden holder frame and moved with `Reparent()` when they are
  appended, much like glimmer-qt's `holder()`.
- **Expansion.** `:hexpand`/`:vexpand` are sizer-item flags (proportion,
  `wxEXPAND`) whose meaning depends on the parent's orientation. They are
  stored on the widget and applied on append, reorder and when a prop changes.
- **Event suppression.** Most wx setters don't emit events, so no
  `QSignalBlocker` equivalent is needed. The exceptions to check are
  `SetValue` on a text control and `SetSelection`.
- **Deletion.** Deleting a child window is immediate. Removal uses
  `Hide()` + `wxTheApp->ScheduleForDestruction`, and the pending deletions
  are flushed before teardown.
- **Fonts and colours.** `SetPixelSize`, `SetNumericWeight` and
  `wxColour("#rrggbb")`. Unset props revert to the parent's font and colour.
- **`:style`.** wx has no Qt style sheets. The backend adds portable props
  instead (`:background`, perhaps `:border`), and `:style` is not supported.
- **Event loop.** Call `wxEntryStart` once per process and `MainLoop()` once
  per run. Closing the frame calls `ExitMainLoop`. Exceptions follow Qt's
  `guard`: catch, store, `ExitMainLoop`, rethrow after the loop.
- **Scheduling.** A zero delay uses `CallAfter` on the frame, which is
  thread-safe. A delayed task uses a one-shot `wxTimer` owned by a per-run
  context. Both are generation-checked under a mutex, as in glimmer-qt, and
  jank roots stay in a `pending` atom until the work runs.
- **Automation.** `:id` is set as the window name and found with
  `FindWindowByName`. `click!`, `choose!` and `press-return!` post the
  matching `wxCommandEvent`, `type!` calls `SetValue`. `screenshot!` blits
  through `wxWindowDC` to a `wxBitmap` and saves it as PNG.

Still to verify early: whether `MainLoop()` can run repeatedly in one process
(the smoke test opens many apps), GTK warnings under Xvfb, and the GC never
collecting fns that wx holds. For the last point, dispatchers stay on the
widget map, as in Qt.

## 2. jank-time-tracker

1. **Split the shared code out of `jktt.qt`.** Move the controller
   (`tracker`, `background!`, the actions and the clock) into a toolkit-free
   `jktt.tracker`. It takes a `later!` fn, so `jktt.qt` and `jktt.wx` become
   thin namespaces that each require their backend.
2. **Share the view.** `tracker-view` moves along with the controller and
   takes a small per-backend `card` props fn: the Qt style sheet, or
   `:background` for wx.
3. **Build and environment.** `tools/jank-env.sh` gains `wx_flags` from
   `wx-config --cxxflags --libs core base`. `build.sh wx` builds
   `target/jktt-wx`, and `build.sh wx-smoke` builds the wx smoke test.
   `devenv.nix` adds `pkgs.wxwidgets_3_2` and `pkgs.xvfb-run`.
4. **Tests.** Move the smoke steps into a namespace that takes the automation
   fns, so Qt and wx run the same 28 assertions. `./run-smoke wx` runs the wx
   version under `xvfb-run`. Kimai GUI e2e for wx comes later.
5. **Docs.** Add `jktt-wx` to the README (build table, architecture, memory).

## Milestones

1. Backend skeleton: window, boxes, label and button, `later!`, and the counter
   example passing under Xvfb.
2. All tags plus automation, with glimmer-qt's smoke test ported and passing.
3. The jktt split, with `jktt-qt` and its smoke test unchanged and passing.
4. `jktt-wx` and the shared smoke test passing, screenshots, README.

## Open questions

- Should the namespace prefix be `glimmer-wxwidgets` (the directory name) or
  the shorter `glimmer-wx`?
- GTK3 only, or keep the bridge portable to wxMSW and wxOSX?
- Is losing per-widget rounded "card" borders acceptable for wx? Native wx
  has no simple equivalent.
