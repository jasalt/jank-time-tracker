# Jank Time Tracker (jktt)

Track time with **Clockify** or a self-hosted **Kimai 2** instance from the
terminal or desktop. Both clients are written in [jank](https://jank-lang.org)
and use the same configuration.

- `jktt`: the command-line client for managing timers and querying entries, projects and tasks.
- `jktt-qt`: the desktop tracker, a Qt Widgets window built with
  the **[cljn-qt](https://github.com/jasalt/cljn-qt)** kernel and its declarative `ui` layer.
  It has the tracker form (description, project, task/activity, billable),
  the elapsed clock, Start/Stop and Save changes, recent entries with Continue
  and Delete, the Today total, Refresh, and a status line.


Time tracker view
<img width="2014" height="1596" alt="mac-tracker" src="https://github.com/user-attachments/assets/5c1e42be-763c-4afe-b819-c59e6a227e5a" />

Reports view
<img width="2014" height="1596" alt="mac-reports" src="https://github.com/user-attachments/assets/0332202a-e8f2-4434-9af6-0f3bab756722" />


Earlier REPL development video

[Screencast_20261201_225920.webm](https://github.com/user-attachments/assets/01078ec3-cb5f-43c4-a9ab-fc90985ad876)

## Requirements

- For the desktop targets, a sibling `../cljn-qt` checkout (or set `CLJN_QT=/path/to/cljn-qt`).
- Either **Nix** with flakes (recommended) or a manual setup.
  - Nix: a [ClojureNative](https://github.com/clojurenative/clojurenative)
    (formerly jank) checkout next to this one (`../clojurenative`, branch
    `llm-macos-fixes`). Run `nix develop` (or `nix develop -c bb build`): it
    provides jank, Qt 6, libcurl and Babashka from one pinned nixpkgs, so
    nothing else is installed or patched. The first run builds jank. Works on
    Linux and macOS (Apple Silicon, offscreen-tested).
  - Manual: jank with working AOT (`jank check-health`), libcurl and Qt 6
    Widgets development files, Babashka (`bb`, tested with 1.13.220 and 1.13.231),
    `setsid` (util-linux) for the warm worker on Linux, and patchelf for
    a Nix-built jank
    (Fedora: `sudo dnf install libcurl-devel qt6-qtbase-devel patchelf`).
- Live Kimai tests require a disposable fixture (e.g. via Podman) and a token file.
- macOS (Apple Silicon): offscreen-tested via the Nix shell. The GUI is
  functionally complete, but two Linux-tuned layout goldens differ — the fresh
  window opens at the platform minimum width (498px instead of the requested
  450px) and one compact-gap alignment check — so `bb smoke` reports
  `293 passed / 2 failed` there. The warm worker also runs attached to the
  terminal (macOS has no `setsid`).
- Inside the [nono](https://nono.sh) sandbox on macOS, Babashka (any GraalVM
  native-image binary) aborts at startup under the default seatbelt policy.
  Run nono with a profile that sets `security.ipc_mode: "full"` (the
  equivalent of seatbelt's `(allow ipc-posix-sem)`), e.g.
  `nono run --profile <file-with-ipc-mode-full> -- …`; nono also denies
  process-info syscalls there, so the warm worker recycles by aliveness
  instead of RSS.

## Build and run

Run `bb tasks` from the checkout root to list available tasks. For example,
`bb test jktt.domain-test` runs one namespace and `bb smoke:dev status` checks
the shared worker.

| Babashka task | Result |
| --- | --- |
| `bb build` | `target/jktt` and `target/jktt-qt` |
| `bb build:cli` / `bb build:qt` | Build an individual binary |
| `bb gui-dev` | Interactive fixture and nREPL |
| `bb test [jktt.domain-test ...]` | Clean unit, contract and CLI tests |
| `bb test:warm` | Unit tests in the shared worker |
| `bb test:tools` | Offline Babashka tooling tests, no Jank build |
| `bb smoke:dev` | Offscreen GUI scenario; `status`, `stop`, `restart` manage the worker |
| `bb smoke:all` | Unit and GUI tests in the worker |
| `bb smoke` | Standalone AOT GUI scenario |
| `bb e2e:kimai:cli OUT [PROJECT_ID ACTIVITY_ID]` | Kimai K01–K11 through the CLI |
| `bb e2e:kimai:gui OUT` | Kimai scenarios through the window |

`JANK=/path/to/jank` picks the jank, `OPT=3` the optimization level. A build
takes about a minute per binary. `tools/jktt/env.clj` resolves the compiler and native flags for builds and tests:
the unpatched Nix Jank can load the HTTP tests but fail to resolve Qt symbols
when using Fedora's Qt. In the Nix shell the helper only collects pkg-config
flags (plus macOS framework translation).

### Kimai integration tests

`bb test/kimai_test.bb` replays the archived CLI transcript and tests the GUI
launcher with a stand-in. It needs no credentials or running server.

For live runs, set `KIMAI_TOKEN_FILE` to a file containing the fixture token.
`KIMAI_URL` defaults to `http://127.0.0.1:8001`. Use a dedicated test user with
no active timer: the scenarios create, edit, stop and delete entries and leave
a completed entry as evidence. Run `bb build:cli` first for the CLI test (or
set `JKTT` to the binary); project and activity IDs default to `1`. The GUI
launcher builds its binaries and expects `E2E Project` and `E2E Activity` first.
Both use a temporary configuration and write results to `OUT`. The CLI stops
on the first failed check; inspect the redacted `cli-transcript.txt` before retrying.

## Usage

```sh
jktt configure --provider kimai --server-url https://kimai.example.com --api-key TOKEN
jktt configure --provider clockify --api-key KEY [--workspace ID|--workspace-name NAME]
jktt discover [--provider NAME] [--server-url URL] [--api-key KEY] [--json]
jktt config [--json]
jktt status [--json]
jktt projects [--json]
jktt tasks --project ID [--json]
jktt start [--description TEXT] [--project ID] [--task ID] [--billable] [--tags A,B]
jktt update [--description TEXT] [--project ID] [--task ID] [--billable] [--tags A,B]
jktt stop
jktt continue <entry-id>
jktt list [--limit N] [--json]
jktt delete <entry-id>
jktt-qt
```

For a running Kimai timer, `jktt update --description ""` clears the description
and `jktt update --tags ""` clears all tags. Omit either flag to keep its value.

On first launch the desktop opens **Settings → Accounts**. Choose Configure,
enter the Kimai server URL and API token or a Clockify API key, then choose
**Save & use**. If Clockify returns several workspaces, select one before
saving. **Save** keeps a second account without switching. **Use account**
verifies it again before switching; switching discards local drafts and paused
state but never stops a server timer. To edit without replacing a key, leave
its field blank. Changing Kimai servers requires entering a token again.

The CLI can also switch with `jktt configure --provider kimai` or
`jktt configure --provider clockify` once saved. A running desktop keeps its
current account until switched in Settings or restarted.

Both interfaces save credentials and workspace settings in a private
`${XDG_CONFIG_HOME:-~/.config}/jktt/config.edn` (mode `0600`, not encrypted).
Each provider retains its own account. The last configured account is active.
Use `jktt config` to inspect it with the API key redacted. Old gtt files and
credential environment overrides are no longer read; configure accounts afresh.

The desktop **Statistics** page shows hours by local day (Monday–Sunday),
stacked by client. The colors match the expandable client totals below.
In **Settings**, enable the optional dashed daily target and adjust its value
(default 8 hours, 0.25–24 hours). Changes save automatically in
`config.edn` alongside the accounts. Fixtures keep them
in memory only.

The desktop loads history back through the start of the week, including the running timer, while showing only 30 recent entries.
The CLI `jktt status` still calculates “Today” from the 30 most recent entries
plus the current timer.

## Interactive GUI development

Run `nix develop -c bb gui-dev` (or `bb gui-dev` in a manual setup) from
a graphical terminal. The fixture window uses the in-memory test provider, not saved
credentials or live services. It starts with a running timer, repeated sessions
that form expandable groups, and time in **Last week** and **Last month** for
Reports. Start, stop, save, continue and delete only change this process's data.

From this directory, `brepl -e '(keys (:entries @jktt.gui-dev/state))'`
inspects the fixture over localhost nREPL (`.nrepl-port`). To restore the sample
data, run `brepl -e '(jktt.gui-dev/reset-fixtures!)'` and click **Refresh**.
To edit the layout live, redefine `jktt.qt/tracker-view` or `jktt.qt/recent-view`, then run
`(jktt.qt/refresh-view!)` to update the existing controls. For controller behavior,
redefine the action in `src/jktt/tracker.jank`. After changing `setup!`, the ctx or
what handlers are given, run `brepl -e "(require 'jktt.qt :reload) (jktt.qt/rebuild!)"`:
it replaces the contents, keeping the native window and fixture data but not unsaved edits.
Use `(jktt.qt/rebuild! :new-window)` only to recreate the native window itself.
Don't `reset!` `jktt.qt/current`;
put new widgets in the ctx's `:parts` atom instead
(see `docs/adr/2026-12-14-one-ctx-per-window.md`). Refresh reloads provider data, not code.
Handler errors appear in the status line and `@jktt.gui-dev/last-error`.

**JIT startup workaround:** In `gui-dev`, opening Reports immediately used to
freeze the UI for about 10 seconds. Reports now shows “Preparing reports…” while
chart drawing and report calculations warm up in the background. You can switch
tabs while it loads.

### Fast GUI checks

For layout edits, refresh the view, then check the visible tracker page in `gui-dev`:

```sh
brepl -e "(require 'jktt.gui-checks) (jktt.gui-checks/check-tracker-layout!)"
```

This returns `:ok?` and measurements at the **current** width without touching
fixture data, resizing the window or clicking controls.

### Fast test iterations

```sh
bb test:warm            # all unit tests (same as bb smoke:dev unit)
bb smoke:dev            # GUI scenario only, with fresh fake data
bb smoke:all            # unit tests, then GUI; both must pass
bb smoke:dev status     # check the worker PID without starting it
bb smoke:dev stop       # release memory or force the next request to start clean
```

These commands share one checkout-local Jank worker (Babashka on Linux, same
build dependencies as the GUI). No terminal session or visible app is needed.
The worker loads each suite on first use, so a unit-only run doesn't initialize
Qt. Allow about 45 seconds for the first unit run and a couple of minutes for
the first GUI scenario. The HTTP transport tests use a local echo server.
Requests serialize via a lock and Unix socket in `target/smoke-dev/`.
The Babashka supervisor and the cold unit launcher each host their HTTP fixture
in-process. `tools/jktt/launch.clj` streams cold unit and AOT smoke output and
requires both a successful exit and a passing summary. Run `bb test:tools` to
check the launchers and supervisor without compiling Jank or launching Qt.

The footer reports `warm`, `reload` with the changed namespaces, or `cold start`.
Edits to existing unit tests and selected application functions (including
`domain`, `view-model` and `qt`) reload in place. Changes to top-level names,
native headers or other unsupported sources start a fresh worker. The worker
also recycles after failure, after 15 idle minutes or at 4 GiB RSS. Use
`bb smoke:dev restart` for a cold GUI run. Reloads can retain state; use
`bb test` for a clean pre-commit check or `bb test jktt.domain-test`
for selected namespaces. Neither smoke runner is required before committing.

For manual control instead, `bb build:smoke-dev` runs a separate interactive
worker. At its prompt, type a command followed by Enter:

- Enter alone repeats with fresh fake data **without** reloading source.
- `v` reloads `jktt.qt`; `t` reloads `jktt.gui-checks` and `jktt.qt-smoke-test`.
  Use `vt` for both. Restart for changes to other namespaces or native headers.
- `q` quits. This interactive loop is not a CI runner.

Reserve the full AOT scenario (`bb smoke`) for explicit requests or concrete,
high-risk AOT checks the JIT runner cannot cover (see `AGENTS.md`).
The `OPT=0 bb smoke` variant uses a separate build cache.

### Tester component playground

In the running `gui-dev` nREPL, open a separate window with seven interactive
navigation previews. The examples use mock text, not the tracker or its data.

```clojure
(require 'jktt.tester)
(jktt.tester/open!)          ; Navigation
(jktt.tester/open! :charts)  ; Charts
```

The Charts tab compares stacked client hours, hourly grid lines, a daily
target and week-to-date totals. Choose a sample week to update all four plots.

To try another component, redefine `scratch-view` in `test/jktt/tester.jank`
and evaluate `(jktt.tester/open!)` again. This rebuilds just the Tester window.
Use `(jktt.tester/close!)` to dispose of it.

### REPL connection from Lima VM host

From the **host**, open a Wayland-forwarded shell:

```sh
waypipe --compress lz4 ssh -F "$HOME/.lima/default/ssh.config" lima-default
```

In **that guest shell**, change to the project directory and run
`QT_QPA_PLATFORM=wayland nix develop -c bb gui-dev`. Setting `QT_QPA_PLATFORM` alone
in a plain SSH shell does not forward a display. The app writes the guest nREPL
port to `.nrepl-port`. On the **host**, run this from the same shared checkout
and leave the tunnel open (for the `default` Lima instance):

```sh
ssh -F "$HOME/.lima/default/ssh.config" -o ExitOnForwardFailure=yes -N \
  -L "127.0.0.1:7888:127.0.0.1:$(cat .nrepl-port)" lima-default
```

In another **host** terminal, verify the window or restore the fixtures:

```sh
brepl -h 127.0.0.1 -p 7888 -e '(some? @jktt.qt/current)'  # => true
brepl -h 127.0.0.1 -p 7888 -e '(jktt.gui-dev/reset-fixtures!)'  # then click Refresh
```

No public nREPL listener is needed. Restart the tunnel after relaunching the
app, since the guest port can change.

## Architecture

The CLI and desktop window use the same application and domain logic. What
is still C++, and why, is in [`docs/boundary.md`](docs/boundary.md).

```
jktt.qt → jktt.tracker ─┐
jktt.cli ──────────────┴─→ jktt.app ──→ jktt.domain
jktt.clockify, jktt.kimai, jktt.config, jktt.curl ──→ jktt.domain, jktt.http
```

| Path | Role |
| --- | --- |
| `src/jktt/domain.jank` | Entries, projects and config as plain maps; running, elapsed, today's total |
| `src/jktt/chrono.jank` | Timestamps and local days, through libc's `gmtime_r`, `localtime_r`, `mktime` and `strftime` |
| `src/jktt/app.jank` | The use cases. A service is a backend factory, a config store and a clock |
| `src/jktt/clockify.jank`, `kimai.jank` | The providers, each a map of functions over a transport |
| `src/jktt/http.jank`, `curl.jank` | Requests and errors; the libcurl transport (30 s timeout, 8 MiB cap), calling libcurl from jank |
| `src/jktt/config.jank` | Private EDN accounts and preferences |
| `src/jktt/cli.jank` | The `jktt` commands |
| `src/jktt/view_model.jank` | Toolkit-independent view rules: option labels, entry text, enablement, status lines |
| `src/jktt/qt.jank` | The cljn-qt window, native scroll integration, combos filled through `:items` and a clock tick independent of row rendering |
| `src/jktt/tracker.jank` | Desktop controller. `cljn-qt.task` delivers provider results on the GUI thread; loads/mutations are serialized and a latest-task slot suppresses obsolete lookups |

## Memory usage

Measured after startup with Clockify account connected:

```
smem -k -P "jktt-qt" -t
PID User     Command                         Swap      USS      PSS      RSS
147392 user     ./target/jktt-qt                   0   110.0M   110.5M   113.8M
```

| Commit                                   | USS   | PSS   | RSS   |
|------------------------------------------|-------|-------|-------|
| 919d903ac1d7b6df08f9a6f6f6fe4699002640e6 | 110.0 | 110.5 | 113.8 |

## Testing

- `bb test`: time, config, JSON transport
  (against a local Babashka HTTP Kit server), Clockify and Kimai contracts (against an
  in-memory transport), use cases and CLI (against an in-memory provider), and
  the view model.
- `bb smoke`: assertions through the real window over the in-memory
  provider: loading, the form, start, save, stop, continue, delete, an error,
  refresh and a handler that throws; stale task lookups, partial Continue
  failure, the busy guard under handler errors, and rows left alone while
  typing. Screenshots go to `target/screenshots`.
- Archived pre-migration Kimai run, [`test-results/2026-12-01T18-50-42Z`](test-results/2026-12-01T18-50-42Z/README.md):
  CLI 33/33, window 13/13 against Kimai 2.69.

## Memory

Pre-migration `jktt-qt` idle with Kimai data loaded, on Xvfb:
80 MB RSS / 70 MB PSS ([evidence](test-results/2026-12-01T18-50-42Z/README.md#memory)).
About 23 MB comes from the jank runtime, mostly
the garbage-collected heap filled while `clojure.core` loads.

## Porting to jank

What it took, as of jank 0.1-alpha:

- **Integer arithmetic is 32-bit when both operands fit in 32 bits**, boxed or
  not: `(* 1000 1764000000)` and `(+ 2000000000 2000000000)` overflow. The
  calendar's sums and products that can leave that range go through `mul` and
  `add`, C++'s operators on longs; other code only adds and subtracts epoch
  milliseconds, which are wide enough to be computed in 64 bits.
- **No protocols or records**: backends and stores are maps of functions.
- **Strings index bytes**: `count`, `nth` and `subs` see UTF-8 bytes; display
  widths walk `seq`, and URL escaping reads the bytes through a `std::string`
  (`nth` gives 0 for a non-ASCII byte).
- **Build in a UTF-8 locale**: jank reads non-ASCII text through the C
  library's locale. With `LANG` unset (or `C`) it rejects literals such as
  `"Loading tasks…"` in `view_model.jank`.
- **Three kinds of exception**: thrown values (`object_ref`), jank's runtime
  errors (`jank.error_ref`) and C++ exceptions, which is also how
  `clojure.data.json` reports malformed text. Whatever must not escape catches
  all three; an exception escaping a `future` ends the process, and one
  escaping `-main` exits 0, so `-main` exits explicitly.
- **Unported core functions**: `flush` (output is written with C's `fputs`
  and `fflush`), `(deref x ms fallback)` (glimmer implements it), `instance?`.
- **cpp-httplib can't be used header-only**: jank compiles with
  `-femulated-tls` and `httplib.h` inlines `std::call_once`, whose thread
  locals live in libstdc++. libcurl's C API has no such problem.
- **A Nix-built jank can't load the system's libcurl or Qt** in its JIT
  (older glibc), and jank loads every module into its JIT, also when
  compiling. `tools/jktt/env.clj` runs the compiler from a copy patched onto
  the system loader; binaries link against the system libraries.

## Credits

- [mr-clean](https://bitbucket.org/sonwh98/mr-clean/) and
  [glimmer](https://github.com/jolt-lang/glimmer) for the original frontend, preserved on branch `archive/pre-jank-qt`.
