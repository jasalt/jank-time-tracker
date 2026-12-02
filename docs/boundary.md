# The C++/jank boundary

Code is jank unless one of three reasons keeps it in C++:

- **Hard limit:** C++, a library or jank's design rules it out, and that isn't
  expected to change.
- **Not yet in jank:** jank lacks something today. The reference says what, and the
  item comes back to the list below once jank has it.
- **Performance (measured):** a measurement shows jank is too slow here.

Every claim below was checked on 2026-12-02 against jank `main` at
[`15a4be9`](https://github.com/jank-lang/jank/commit/15a4be957ebe655fd2ef1b9cc1c8221798c94fdd)
(clang and LLVM 23.1.0) and libcurl 8.22.0. "Validated" means a probe ran the
jank form. The glimmer and glimmer-qt boundary, and the jank issue drafts, are
in [jankyard's `docs/`](https://github.com/jasalt/jankyard/tree/master/docs).
When code crosses the boundary, update this file in the same commit.

## What is still C++, and why

All of it is in `src/jktt/native.hpp`.

| C++ | Reason |
|---|---|
| Calendar arithmetic: `days_from_civil`, `parse_timestamp`, `utc_tm`, `format_timestamp`, `local_offset`, `local_day_start`, `fixed_day_start`, `format_civil` | **Not yet in jank.** jank multiplies two integers that fit in 32 bits with 32-bit arithmetic ([#1208](https://github.com/jank-lang/jank/issues/1208)). `(* 1000 1764000000)` gives `-1231558656`, also with `(long …)` (validated). C++'s operator on longs, `(cpp/* (cpp/cast cpp/long a) (cpp/cast cpp/long b))`, works (validated), and `chrono/now-ms` and `seconds->ms` use it. The calendar has a product on almost every line, though, so it stays C++ until #1208. |
| `file_mode`, a test helper reading a file's permission bits | **Not yet in jank.** `cpp/cast` refuses `std::filesystem::perms` → `int` (validated). `struct stat` can't be named: `cpp/stat.` resolves to the `stat` function ("No matching overload of the `stat` function", validated). |

No code is in C++ for performance. Nothing here has been measured: the
calendar functions run a few times per render, and the transport is bound by
the network.

## Moved to jank

| What | Was | Commit | What it took |
|---|---|---|---|
| Reading the environment | `env_has`, `env_get` | `0ee9a09` | `cpp/getenv` with a null check. The call sits in a helper not named `getenv`, because of the shadowing quirk listed below. |
| The CLI's output | `write_stream` | `0ee9a09` | `cpp/fputs` and `cpp/fflush` (jank's `flush` is a `TODO`). |
| Whether the configuration file exists | `file_exists` | `64c61fb` | `std::filesystem::is_regular_file` with an `error_code`. |
| The clock | `now_ms`, `seconds_to_ms`, `format_clock` | `8aa4c7d` | `clock_gettime` and `cpp/*` on longs. jank's `format` takes `std::format`'s syntax (`{:02}`), not `%02d`. |
| Percent-encoding URLs | `url_escape` | `6750018` | Bytes read through a `std::string`: `(int (nth s i))` on a jank string gives 0 for a non-ASCII byte. |
| The libcurl transport | `curl.hpp` | `a44e811` (test `f3b314a`) | Variadic `curl_easy_setopt` with every value given its C type. The body goes to an `open_memstream` buffer through libcurl's default `fwrite`, because a jank fn can't be a C function pointer. `CURLOPT_MAXFILESIZE_LARGE` replaces the write callback's 8 MiB cap. |
| Writing the configuration file | `write_private` | `532c07e` | `mkstemp` on a `std::string`'s buffer, `write`/`fsync`/`close`/`rename`, and `errno` read in the `let` right after the call that failed. |

## To validate and implement in jank

- [ ] **The calendar in jank:** with `cpp/*` for each product now, or plain
  jank after [#1208](https://github.com/jank-lang/jank/issues/1208). First
  validate `std::tm` with `gmtime_r`, `localtime_r`, `mktime` and `strftime`
  from jank. Parsing can read bytes through a `std::string`, as `http/escape`
  does.
- [ ] **`file_mode`:** try naming `struct stat` another way (an older
  `cpp/type` string form?), or a cast from `perms` once jank allows enum casts.
- [ ] **Report to jank, after checking for existing issues:**
  - A jank fn named like a C function it calls shadows it. The generated C++
    names the fn's reference to itself after the fn, and that happens with
    `cpp/std.getenv` too.
  - `(int (nth s i))` on a jank string gives 0 for a non-ASCII byte.
  - `cpp/cast` refuses enum casts (`int` → enum, enum class → `int`).
  - jank's `format` takes `std::format`'s syntax, which the book's
    differences page doesn't mention.
- [ ] Watch upstream: [#1208](https://github.com/jank-lang/jank/issues/1208),
  [#47](https://github.com/jank-lang/jank/issues/47) (native values across
  fns), [#1029](https://github.com/jank-lang/jank/issues/1029) (one exception
  type: `failure` catches three), the `flush` and `load-string` `TODO`s in
  jank's `clojure.core`, and `load-file`, which it doesn't define.
