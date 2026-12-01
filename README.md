# Jank Time Tracker (jktt)

A port of [gtt](../time-tracker-factory/gtt)'s command line and desktop
tracker to [jank](https://jank-lang.org), following its Zig port
[ztt](../time-tracker-factory/ztt) closely. Like them it tracks time against
**Clockify** or a self-hosted **Kimai 2**, and it shares gtt's configuration
file, so any of the clients can be used on the same setup.

- `jktt`: the command line, with gtt's commands, flags and JSON field names.
- `jktt-qt`: the desktop tracker, a Qt Widgets window built with
  [glimmer](../jankyard/glimmer) and [glimmer-qt](../jankyard/glimmer-qt).
  It has the tracker form (description, project, task/activity, billable),
  the elapsed clock, Start/Stop and Save changes, recent entries with Continue
  and Delete, the Today total, Refresh, and a status line.

![jktt-qt with a continued Kimai timer](test-results/2026-12-01T18-50-42Z/jktt-qt-continued.png)

## Requirements

- jank with working AOT (`jank check-health`).
- libcurl and Qt 6 Widgets development files, and patchelf for a Nix-built
  jank (Fedora: `sudo dnf install libcurl-devel qt6-qtbase-devel patchelf`).
- A [jankyard](../jankyard) checkout next to this one, for glimmer and
  glimmer-qt (or set `GLIMMER=/path/to/jankyard`).
- For the tests: python3; for the Kimai tests also jq and podman.

## Build and run

| Command | Result |
| --- | --- |
| `./build.sh` | `target/jktt` and `target/jktt-qt` |
| `./build.sh cli` / `./build.sh qt` | only one of them |
| `./run-tests` | unit, contract and CLI tests under the JIT; no network or display |
| `./run-smoke` | drives the real window over a fake backend, headless |
| `scripts/kimai-cli-e2e.sh OUT` | KIMAI-TESTING.md's K01–K11 through the CLI |
| `scripts/kimai-gui-e2e.sh OUT` | the interactive scenarios through the window |

`JANK=/path/to/jank` picks the jank, `OPT=3` the optimization level. A build
takes about a minute per binary.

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

Configuration lives in `${XDG_CONFIG_HOME:-~/.config}/gtt/config.json` (mode
0600), gtt's file, with gtt's fallback to the legacy clockify-tui file.
`GTT_PROVIDER`, `GTT_SERVER_URL`, `GTT_API_KEY`, `GTT_USER_ID`,
`GTT_WORKSPACE_ID`, `GTT_WORKSPACE_NAME` and, for Clockify, the `CLOCKIFY_*`
variables override it.

**Known limitation:** In both `jktt status` and the desktop tracker, “Today”
uses the 30 most recent entries plus the current timer. If more entries overlap
this local day, the displayed total omits the older ones. Like gtt and ztt,
jktt does not make a separate date-filtered request for the full day.

## Interactive GUI development

Run `./build.sh gui-dev` in the display session (`QT_QPA_PLATFORM=wayland`
for Wayland). The fixture window uses the in-memory test provider, not saved
credentials or live services. It starts with two completed entries and a running
timer. Start, stop, save, continue and delete only change this process's data.

From this directory, `brepl -e '(keys (:entries @jktt.gui-dev/state))'`
inspects the fixture over localhost nREPL (`.nrepl-port`). To restore the sample
data, run `brepl -e '(jktt.gui-dev/reset-fixtures!)'` and click **Refresh**.
Closing the window ends the development process.

### REPL connection from Lima VM host

In the **VM's Wayland session**, run `QT_QPA_PLATFORM=wayland ./build.sh gui-dev`
from the project directory. This loads the fixtures and writes the guest nREPL
port to `.nrepl-port`. On the **host**, run this from the same shared checkout
and leave the tunnel open (for the `default` Lima instance):

```sh
ssh -F "$HOME/.lima/default/ssh.config" -o ExitOnForwardFailure=yes -N \
  -L "127.0.0.1:7888:127.0.0.1:$(cat .nrepl-port)" lima-default
```

In another **host** terminal, verify the window or restore the fixtures:

```sh
brepl -h 127.0.0.1 -p 7888 -e '(some? @glimmer-qt.core/window)'  # => true
brepl -h 127.0.0.1 -p 7888 -e '(jktt.gui-dev/reset-fixtures!)'  # then click Refresh
```

No public nREPL listener is needed. Restart the tunnel after relaunching the
app, since the guest port can change.

Waypipe can be on host to show the graphical window on host Wayland compositor:

```sh
waypipe --compress lz4 ssh -F /home/user/.lima/default/ssh.config lima-default
```

## Architecture

gtt's layering; dependencies point inward:

```
jktt.cli, jktt.qt ──→ jktt.app ──→ jktt.domain
jktt.clockify, jktt.kimai, jktt.config, jktt.curl ──→ jktt.domain, jktt.http
```

| Path | Role |
| --- | --- |
| `src/jktt/domain.jank` | Entries, projects and config as plain maps; running, elapsed, today's total |
| `src/jktt/chrono.jank`, `native.hpp` | Timestamps and local days, in C++ (see below) |
| `src/jktt/app.jank` | The use cases. A service is a backend factory, a config store and a clock |
| `src/jktt/clockify.jank`, `kimai.jank` | The providers, each a map of functions over a transport |
| `src/jktt/http.jank`, `curl.jank`, `curl.hpp` | Requests and errors; the libcurl transport (30 s timeout, 8 MiB cap) |
| `src/jktt/config.jank` | gtt's config file and environment overrides |
| `src/jktt/cli.jank` | The `jktt` commands |
| `src/jktt/view_model.jank` | ztt's toolkit-independent view rules: option labels, entry text, enablement, status lines |
| `src/jktt/qt.jank` | The window. Use cases run in worker futures and answer on the GUI thread; loads and mutations are serialized; a sequence number drops stale task lists |

## Testing

- `./run-tests`: 51 tests, 198 assertions. Time, config, JSON transport
  (against a local python3 server), Clockify and Kimai contracts (against an
  in-memory transport), use cases and CLI (against an in-memory provider), and
  the view model.
- `./run-smoke`: 28 assertions through the real window over the in-memory
  provider: loading, the form, start, save, stop, continue, delete, an error
  and refresh, with screenshots in `target/screenshots`.
- The latest Kimai run, [`test-results/2026-12-01T18-50-42Z`](test-results/2026-12-01T18-50-42Z/README.md):
  CLI 33/33, window 13/13 against Kimai 2.69.

## Memory

`jktt-qt` idle with a Kimai's data loaded, on Xvfb:
80 MB RSS / 70 MB PSS ([evidence](test-results/2026-12-01T18-50-42Z/README.md#memory)).
ztt reports 47 MB / 37 MB for `ztt-qt` and 169 MB / 157 MB for `gtt-fyne`
on the same kind of setup. About 23 MB of jktt's is jank's runtime, mostly
the garbage-collected heap filled while `clojure.core` loads.

## Differences from gtt and ztt

- JSON output is sorted by key (jank's `clojure.data.json`); the names and
  values are gtt's, and a missing timestamp is `null`, as in ztt.
- The snapshot loads the running timer, recent entries and projects one after
  the other; gtt and ztt load them concurrently.
- The window uses the platform's style rather than ztt's dark theme.
- Clockify projects' billable/archived flags and Kimai's dropping of other
  projects' activities follow ztt's fixes.
- Messages and help refer to `jktt`.

## Porting to jank

What it took, as of jank 0.1-alpha:

- **Integer arithmetic is 32-bit when both operands fit in 32 bits**, boxed or
  not: `(* 1000 1764000000)` overflows. All calendar arithmetic is C++, and
  jank code only adds and subtracts epoch milliseconds, which are wide enough
  to be computed in 64 bits.
- **No protocols or records**: backends and stores are maps of functions.
- **Strings index bytes**: `count`, `nth` and `subs` see UTF-8 bytes; display
  widths walk `seq`, and URL escaping is C++.
- **Three kinds of exception**: thrown values (`object_ref`), jank's runtime
  errors (`jank.error_ref`) and C++ exceptions, which is also how
  `clojure.data.json` reports malformed text. Whatever must not escape catches
  all three; an exception escaping a `future` ends the process, and one
  escaping `-main` exits 0, so `-main` exits explicitly.
- **Unported core functions**: `flush` (output is written through C++),
  `(deref x ms fallback)` (glimmer implements it), `instance?`.
- **cpp-httplib can't be used header-only**: jank compiles with
  `-femulated-tls` and `httplib.h` inlines `std::call_once`, whose thread
  locals live in libstdc++. libcurl's C API has no such problem.
- **A Nix-built jank can't load the system's libcurl or Qt** in its JIT
  (older glibc), and jank loads every module into its JIT, also when
  compiling. `tools/jank-env.sh` runs the compiler from a copy patched onto
  the system loader; binaries link against the system libraries.

## Credits

- [gtt](https://github.com/jasalt/go-time-tracker) and its Zig port ztt,
  whose CLI, Kimai test runner and view model this follows.
- [mr-clean](https://bitbucket.org/sonwh98/mr-clean/) and
  [glimmer](https://github.com/jolt-lang/glimmer) for the reactive model.
