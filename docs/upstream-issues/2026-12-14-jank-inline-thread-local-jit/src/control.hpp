#pragma once

// Same as state.hpp without thread_local: works.
namespace demo
{
  inline int *current{};
  inline void clear() { current = nullptr; }
  inline int is_set() { return current ? 1 : 0; }
}
