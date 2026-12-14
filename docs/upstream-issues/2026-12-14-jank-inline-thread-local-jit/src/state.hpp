#pragma once

// An initialized `inline thread_local` variable. Each jank function that uses
// it is a separate JIT module, so the variable is defined in more than one.
namespace demo
{
  inline thread_local int *current{};
  inline void clear() { current = nullptr; }
  inline int is_set() { return current ? 1 : 0; }
}
