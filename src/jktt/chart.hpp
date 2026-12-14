#pragma once
#include "cljn_qt/widget.hpp"
#include <QImage>
#include <QPainter>
#include <mutex>
#include <stdexcept>
#include <utility>

/* The chart draws through painter(): the widget's during a paint event on
 * the GUI thread, or an off-screen image's on a worker (warm-up, see
 * jktt.chart/warm-up!). One drawing function then serves both, and a worker
 * never touches a widget.
 *
 * `current` is a plain global guarded by `lock`, held for a whole drawing,
 * so the two threads take turns. It must not be thread_local: an inline
 * thread_local in a header crashes jank's JIT (LLVM ORC emutls bug, see
 * docs/upstream-issues/2026-12-14-jank-inline-thread-local-jit/). Lock
 * order is always this lock, then the JIT's, so taking turns can't
 * deadlock. */
namespace jktt_chart
{
  inline QPainter *current{};
  inline std::mutex lock;

  inline QPainter &painter()
  {
    if(!current) throw std::runtime_error{ "chart: drawing outside a paint" };
    return *current;
  }

  // Run f with p as the painter, one drawing at a time.
  inline void with_painter(QPainter &p, jank::runtime::object_ref f)
  {
    std::lock_guard const guard{ lock };
    struct restore
    {
      QPainter *previous;
      ~restore() { current = previous; }
    } r{ std::exchange(current, &p) };
    f.call();
  }

  // During the widget's paint event (GUI thread).
  inline void on_widget(jank::runtime::object_ref f) { with_painter(jqt_widget::painter(), f); }

  // Into a throwaway image; any thread (QImage painting is thread-safe).
  inline void offscreen(int width, int height, jank::runtime::object_ref f)
  {
    QImage image{ width, height, QImage::Format_ARGB32_Premultiplied };
    image.fill(Qt::transparent);
    QPainter p{ &image };
    p.setRenderHint(QPainter::Antialiasing);
    with_painter(p, f);
  }
}
