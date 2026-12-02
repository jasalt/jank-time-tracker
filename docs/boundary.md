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
When code crosses the boundary, update this file, citing the commit that moved it.

## What is still C++, and why

All of it is in `src/jktt/native.hpp`.

| C++ | Reason |
|---|---|
| Calendar arithmetic: `days_from_civil`, `parse_timestamp`, `utc_tm`, `format_timestamp`, `local_offset`, `local_day_start`, `fixed_day_start`, `format_civil` | **Not yet in jank.** jank multiplies two integers that fit in 32 bits with 32-bit arithmetic ([#1208](https://github.com/jank-lang/jank/issues/1208)). `(* 1000 1764000000)` gives `-1231558656`, also with `(long …)` (validated). C++'s operator on longs, `(cpp/* (cpp/cast cpp/long a) (cpp/cast cpp/long b))`, works (validated), and `chrono/now-ms` and `seconds->ms` use it. The calendar has a product on almost every line, though, so it stays C++ until #1208. |

No code is in C++ for performance. Nothing here has been measured: the
calendar functions run a few times per render.

## Moved to jank

| What | Was | Commit | What it took |
|---|---|---|---|
| Reading the environment | `env_has`, `env_get` | `0ee9a09` | `cpp/getenv` with a null check. The call sits in a helper not named `getenv`: a jank fn shadows a global C function of its name, also through `cpp/std.` ([#1186](https://github.com/jank-lang/jank/issues/1186)). |
| The CLI's output | `write_stream` | `0ee9a09` | `cpp/fputs` and `cpp/fflush` (jank's `flush` is a `TODO`). |
| Whether the configuration file exists | `file_exists` | `64c61fb` | `std::filesystem::is_regular_file` with an `error_code`. |
| The clock | `now_ms`, `seconds_to_ms`, `format_clock` | `8aa4c7d` | `clock_gettime` and `cpp/*` on longs. jank's `format` takes `std::format`'s syntax (`{:02}`), not `%02d`. |
| Percent-encoding URLs | `url_escape` | `6750018` | Bytes read through a `std::string`: `(int (nth s i))` on a jank string gives 0 for a non-ASCII byte ([`string-nth-bytes`](https://github.com/jasalt/jankyard/tree/master/docs/upstream-issues/2026-12-02-jank-string-nth-bytes)). |
| The libcurl transport | `curl.hpp` | `a44e811` (test `f3b314a`) | Variadic `curl_easy_setopt` with every value given its C type. The body goes to an `open_memstream` buffer through libcurl's default `fwrite`, because a jank fn can't be a C function pointer. `CURLOPT_MAXFILESIZE_LARGE` replaces the write callback's 8 MiB cap. |
| A file's permission bits, for the config test | `file_mode` | `f86d0f6` | `std::filesystem::status`, and `cpp/unsafe-cast` from `perms` to `int`: `cpp/cast` refuses it ([`cpp-cast-downcast`](https://github.com/jasalt/jankyard/tree/master/docs/upstream-issues/2026-12-02-jank-cpp-cast-downcast)), and `struct stat` can't be named from jank ([`struct-hidden-by-function`](https://github.com/jasalt/jankyard/tree/master/docs/upstream-issues/2026-12-02-jank-struct-hidden-by-function)). |
| Writing the configuration file | `write_private` | `532c07e` | `mkstemp` on a `std::string`'s buffer, `write`/`fsync`/`close`/`rename`, and `errno` read in the `let` right after the call that failed. |

## To validate and implement in jank

- [ ] **The calendar in jank:** with `cpp/*` for each product now, or plain
  jank after [#1208](https://github.com/jank-lang/jank/issues/1208). First
  validate `std::tm` with `gmtime_r`, `localtime_r`, `mktime` and `strftime`
  from jank. Parsing can read bytes through a `std::string`, as `http/escape`
  does.
- [x] **Checked against jank's issues and drafted** (2026-12-02, jankyard's
  [`jank-issues.md`](https://github.com/jasalt/jankyard/tree/master/docs/upstream-issues/jank-issues.md)):
  - The fn shadowing a C function is [#1186](https://github.com/jank-lang/jank/issues/1186).
    A comment is drafted: qualifying with `cpp/std.` doesn't help.
  - `(int (nth s i))` giving 0: drafted, `string-nth-bytes`.
  - Enum casts: added to the `cpp-cast-downcast` draft. `cpp/unsafe-cast` works.
  - `format` taking `std::format`'s syntax: by design (its docstring says so),
    not filed.
  - Found while checking: under `LANG=C`, jank can't read non-ASCII literals
    and `int` of a non-ASCII character is 0 (drafted, `utf8-locale`).
- [ ] Send the drafts and the #1186 comment by hand. jankyard's
  [`jank-issues.md`](https://github.com/jasalt/jankyard/tree/master/docs/upstream-issues/jank-issues.md) lists them under "Drafts to send
  manually"; none is posted from here.
- [ ] Watch upstream: [#1208](https://github.com/jank-lang/jank/issues/1208),
  [#1186](https://github.com/jank-lang/jank/issues/1186),
  [#47](https://github.com/jank-lang/jank/issues/47) (native values across
  fns), [#1029](https://github.com/jank-lang/jank/issues/1029) (one exception
  type: `failure` catches three), the `flush` and `load-string` `TODO`s in
  jank's `clojure.core`, and `load-file`, which it doesn't define.
