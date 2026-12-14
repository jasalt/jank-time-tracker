# A watch that calls remove-watch or add-watch on its own atom deadlocks

Status: found 2026-12-14 in jank-time-tracker; not reported yet.
Upstream: [clojurenative/clojurenative issues](https://github.com/clojurenative/clojurenative/issues).
Duplicate check, 2026-12-14 (GitHub API, clojurenative/clojurenative issues):
`remove-watch`, `remove_watch`, `add-watch`, `notify_watches`,
`watch deadlock` and `deadlock` found nothing that matches. The watch
functions came in
[#517](https://github.com/clojurenative/clojurenative/issues/517) (closed).
The code below is unchanged on `main`, checked 2026-12-14: the last commit to
`atom.cpp` is `48fe7cb` (2026-08-17).

Local context: the tracker starts its chart warm-up from a one-shot watch on
its state atom, once the first snapshot has loaded. The watch removed itself,
and the window froze with no output. The workaround is to leave the watch in
place and use a flag so it runs only once.

Run `./run.sh`, with `JANK=…` if jank isn't on `PATH`. Expected output:
`repro exit status: 124` and `add exit status: 124` (both hang until the
timeout), then `control exit status: 0`.

---

## Issue draft

**Title:** `remove-watch` / `add-watch` inside a watch function deadlocks

## Description

A watch function that calls `remove-watch` or `add-watch` on the atom it is
watching hangs forever. A one-shot watch, which removes itself on its first
call, is a common Clojure idiom, and in Clojure it works.

## Reproduction steps

`src/repro.jank`:

```clojure
;; A one-shot watch: it removes itself when called. Clojure prints "removed"
;; and "done"; jank hangs in remove-watch.
(ns repro)

(defn -main [& _]
  (let [a (atom 0)]
    (add-watch a :once (fn [k r _ _] (remove-watch r k) (println "removed")))
    (swap! a inc)
    (println "done")))
```

```sh
timeout 60 jank --module-path src run-main repro   # prints nothing, exit 124
```

`src/add.jank` calls `add-watch` from a watch instead, and hangs the same
way. `src/control.jank` has a watch that doesn't touch the watches; it
prints `called` and `done` and exits 0.

Stack of the hung thread (`eu-stack`):

```text
#0 syscall
#1 folly::detail::futexWaitImpl(...)
#2 folly::SharedMutexImpl<...>::yieldWaitForZeroBits<...>
#3 folly::SharedMutexImpl<...>::lockExclusiveImpl<...>
#4 jank::runtime::obj::atom::remove_watch(oref<object>)
#5 jank::runtime::remove_watch(oref<object>, oref<object>)
   … the watch fn …
   jank::runtime::obj::notify_watches(atom_ref, object_ref, object_ref)
   jank::runtime::obj::atom::swap(...)
```

Expected: the same result as Clojure. `"removed"` and `"done"` are printed,
and later changes to the atom don't call the removed watch.

### Cause

In `compiler+runtime/src/cpp/jank/runtime/obj/atom.cpp`, `notify_watches`
holds `watches.rlock()` while it calls each watch fn. `add_watch` and
`remove_watch` take `watches.wlock()`. A `folly::Synchronized` shared mutex
can't be upgraded from a read lock to a write lock on the same thread, so the
thread waits on itself.

```cpp
static void notify_watches(atom_ref const a, object_ref const old_val, object_ref const new_val)
{
  auto const locked_watches(a->watches.rlock());
  for(auto const &entry : (*locked_watches)->data)
  {
    …
    fn.call(entry.first, a, old_val, new_val);   // may call remove_watch → wlock()
  }
}
```

`watches` holds an immutable `persistent_hash_map`, so a fix can copy the
map reference under the lock and call the watches after releasing it. This
matches Clojure's `ARef.notifyWatches`, which iterates over a snapshot of
the watches map.

```cpp
static void notify_watches(atom_ref const a, object_ref const old_val, object_ref const new_val)
{
  auto const watches{ *a->watches.rlock() };
  for(auto const &entry : watches->data)
  { … }
}
```

The same pattern may exist in other reference types with watches (`ref`,
`agent`, `var`), if they have them. I didn't check.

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

We hit this in a Qt app: a one-shot watch on the app's state atom, waiting
for the first data load, removed itself. The GUI thread hung in
`atom::remove_watch` with no error. Our workaround is to keep the watch and
use a flag to make it run once.

## I acknowledge that
- [ ] I have searched the jank repository (both open and closed Issues) and confirm this is not a duplicate of an existing issue.
- [ ] I have checked the "Preview" tab on all text fields to ensure that everything looks right, and have wrapped all configuration and code in code blocks with a group of three backticks (` ``` `) on separate lines.
