# The JIT segfaults when an :include'd header has an `inline thread_local` variable

Status: found 2026-12-14 in jank-time-tracker; not reported yet.
Upstream: [clojurenative/clojurenative issues](https://github.com/clojurenative/clojurenative/issues).
Cause: an LLVM ORC bug that is already fixed on LLVM `main`
([#209717](https://github.com/llvm/llvm-project/pull/209717)) but in no
release yet. This report is about jank: its one-module-per-function JIT makes
the bug easy to hit, and no jank option avoids it.
Duplicate check, 2026-12-14 (GitHub API, clojurenative/clojurenative issues):
`thread_local`, `emutls`, `IRMaterializationUnit` and `deferred_cpp_function`
found nothing that matches. Related, but a different mechanism:
[#854](https://github.com/clojurenative/clojurenative/issues/854)
(thread_local destructors at process exit).

Local context: in jank-time-tracker's JIT dev mode, a Statistics chart
warm-up drew through a header with `inline thread_local QPainter *current{}`.
It segfaulted on every run. At first that looked like a race between a
`future` and the GUI thread compiling at the same time, but the minimal repro
below is single-threaded.

Everything needed is in this directory. Run `./run.sh`, with `JANK=…` and
`CLANG_REPL=…` if those aren't on `PATH`. Expected output:
`repro exit status: 139`, `control exit status: 0`,
`clang-repl exit status: 139` (3 of 3 runs).

---

## Issue draft

**Title:** JIT segfaults when an `:include`d header declares an `inline thread_local` variable

## Description

When a namespace `:include`s a header with an initialized `inline
thread_local` variable, and two functions in it use the variable, the JIT
segfaults when it compiles the second one. This happens on any thread, with
`--lazy` (the default) and with `--eager`.

The crash is inside LLVM ORC, in `IRMaterializationUnit::discard`. jank
compiles each function into its own JIT module, and each module includes the
header again, so the variable is defined in more than one module. That is the
case ORC mishandles.

## Reproduction steps

`src/state.hpp`:

```cpp
#pragma once

// An initialized `inline thread_local` variable. Each jank function that uses
// it is a separate JIT module, so the variable is defined in more than one.
namespace demo
{
  inline thread_local int *current{};
  inline void clear() { current = nullptr; }
  inline int is_set() { return current ? 1 : 0; }
}
```

`src/repro.jank`:

```clojure
;; Two functions use an `inline thread_local` from an :include'd header. The
;; second one to be JIT-compiled defines the variable again, and LLVM's ORC
;; segfaults discarding the duplicate.
(ns repro
  (:include "state.hpp"))

(defn clear [] (cpp/demo.clear) nil)
(defn is-set [] (cpp/demo.is_set))

(defn -main [& _]
  (clear)
  (println "is-set:" (is-set)))
```

```sh
jank -I src --module-path src run-main repro    # Segmentation fault, exit 139
jank --eager -I src --module-path src run-main repro    # the same
```

`src/control.jank` is the same program with `src/control.hpp`, which drops
`thread_local`. It prints `is-set: 0` and exits 0.

The bug reproduces with plain `clang-repl`, without jank (`clang-repl.cpp`,
fed on stdin):

```cpp
inline thread_local int *x{};
void a() { x = 0; }
a();
int b() { return !!x; }
b()
```

| Program | Result |
| --- | --- |
| `repro.jank` (lazy, the default) | segfault, 3/3 |
| `repro.jank` with `--eager` | segfault, 2/2 |
| `control.jank` (no `thread_local`) | exits 0, 3/3 |
| `clang-repl` 21.1.8, 22.1.8, 23.1.0 | segfault, 3/3 on each |
| `clang-repl --Xcc=-fno-emulated-tls` | segfault (ORC forces emulated TLS) |

Backtrace from jank (`coredumpctl`):

```text
#0 std::_Rb_tree_rebalance_for_erase(...)
#1 llvm::orc::IRMaterializationUnit::discard(JITDylib const&, SymbolStringPtr const&)
#2 llvm::orc::JITDylib::defineImpl(MaterializationUnit&)
#3 llvm::orc::IRLayer::add(ResourceTracker, ThreadSafeModule)
#4 llvm::orc::LLJIT::addIRModule(ResourceTracker, ThreadSafeModule)
#5 clang::OrcIncrementalExecutor::addModule(PartialTranslationUnit&)
#6 clang::Interpreter::ParseAndExecute(StringRef, Value*)
#7 jank::jit::processor::eval_string(...)
#8 jank::runtime::obj::deferred_cpp_function::realize()
#9 jank::runtime::obj::deferred_cpp_function::call()
```

Expected: functions can use a header's `inline thread_local` variables, as
they can in AOT-compiled programs.

### Cause

The JIT forces emulated TLS, which lowers a `thread_local` variable to a
`__emutls_v.<var>` symbol. An initialized variable also gets a weak
(`linkonce_odr`) `__emutls_t.<var>` symbol. `IRMaterializationUnit` records
`__emutls_t.<var>` in `SymbolFlags` but not in `SymbolToDefinition`.

When a second module defines the same weak symbol, `JITDylib::defineImpl`
discards the duplicate through `IRMaterializationUnit::discard`. That lookup
misses and dereferences `end()`, which corrupts the heap. The code is in
`llvm/lib/ExecutionEngine/Orc/Layer.cpp`: lines 71-72 on `release/23.x`;
on `main`, line 73 adds the missing entry.

Fixed on LLVM `main` by
[#207161](https://github.com/llvm/llvm-project/pull/207161), merged
2026-07-06, and its history:

- Reverted in #207775, relanded in #208413.
- Reverted again in #209260, a day before the 23.x branch cut.
- Relanded as [#209717](https://github.com/llvm/llvm-project/pull/209717),
  merged 2026-08-18.

As of 2026-12-14 the fix is not on `release/23.x`, and the latest release,
llvmorg-23.1.7 (2026-12-02), is affected.

### Suggestions

- Move to an LLVM release with #209717 once one exists, or carry the patch
  in jank's LLVM build. The fix is a single line.
- Until then, mention the limitation in the C++ interop docs. The user-side
  workaround is to keep `thread_local` variables out of headers that
  JIT-compiled code includes. Plain `inline` variables are fine.

## jank health check

jank built by Nix from `main` at
[`15a4be9`](https://github.com/jank-lang/jank/commit/15a4be957ebe655fd2ef1b9cc1c8221798c94fdd)
(2026-11-27), clang and LLVM 23.1.0.

```text
─ ✅ operating system: linux
─ ✅ default triple: x86_64-unknown-linux-gnu
─ ✅ jank version: jank-0.1-alpha
─ ✅ jank cmake build type: Release
─ ✅ configured clang path: /nix/store/zc59v8j8rz75vkg4dispqcrh50d0lf97-clang-wrapper-23.1.0/bin/clang++ (found)
─ ✅ jank runtime initialized
─ ✅ jank can jit compile c++
─ ✅ jank can aot compile working binaries
```

## Machine information

```text
Linux lima-default 6.19.10-300.fc44.x86_64 #1 SMP PREEMPT_DYNAMIC Wed Mar 25 18:23:49 UTC 2026 x86_64 GNU/Linux
```

## Additional context

We hit this in a Qt app. A header held the painter as
`inline thread_local QPainter *current{}`, so that a `future` could draw into
an off-screen `QImage` while the GUI thread painted widgets. The first
off-screen draw segfaulted in every run. Because the GUI thread was compiling
other code at the same moment, it looked like a JIT concurrency bug, but the
second thread had nothing to do with it.

## I acknowledge that
- [ ] I have searched the jank repository (both open and closed Issues) and confirm this is not a duplicate of an existing issue.
- [ ] I have checked the "Preview" tab on all text fields to ensure that everything looks right, and have wrapped all configuration and code in code blocks with a group of three backticks (` ``` `) on separate lines.
