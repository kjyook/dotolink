import { useEffect, useMemo, useRef, useState, type ReactElement } from 'react';
import { AccessibilityInfo, type LayoutRectangle, type ScrollView, type View } from 'react-native';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import { translateText } from '../../components/ui/localization';

export function DragHandle({ enabled, start, update, finish, children }: {
  enabled: boolean; start: (y: number) => void; update: (y: number) => void; finish: (success: boolean) => void; children: ReactElement;
}) {
  const callbacks = useRef({ start, update, finish }); callbacks.current = { start, update, finish };
  const gesture = useMemo(() => Gesture.Pan().enabled(enabled).activateAfterLongPress(200).runOnJS(true)
    .onStart(event => callbacks.current.start(event.absoluteY)).onUpdate(event => callbacks.current.update(event.absoluteY))
    .onFinalize((_event, success) => callbacks.current.finish(success)), [enabled]);
  return <GestureDetector gesture={gesture}>{children}</GestureDetector>;
}

/**
 * Long-press drag reordering inside one scroll viewport. Only a completed handle gesture commits;
 * the preview order never mutates the caller's draft.
 */
export function useDragReorder({ ids, locked, onCommit }: {
  ids: readonly string[]; locked: boolean; onCommit: (id: string, to: number) => void;
}) {
  const [preview, setPreview] = useState<readonly string[] | null>(null), [dragging, setDragging] = useState<string | null>(null);
  const scroll = useRef<ScrollView>(null), viewport = useRef<View>(null);
  const positions = useRef<Record<string, { y: number; height: number }>>({});
  const geometry = useRef({ top: 0, height: 0, offset: 0, content: 0 });
  const drag = useRef<{ id: string; order: readonly string[]; pointer: number; timer: ReturnType<typeof setInterval> | null } | null>(null);
  const disabled = useRef(locked); disabled.current = locked;
  const commit = useRef(onCommit); commit.current = onCommit;
  const finish = (accepted: boolean) => {
    const current = drag.current;
    if (current?.timer) clearInterval(current.timer);
    drag.current = null; setPreview(null); setDragging(null);
    if (accepted && current && !disabled.current) {
      const to = current.order.indexOf(current.id);
      commit.current(current.id, to);
      AccessibilityInfo.announceForAccessibility(translateText(`방문 순서를 ${to + 1}번째로 변경했어요.`));
    }
  };
  useEffect(() => { if (locked) finish(false); }, [locked]);
  useEffect(() => () => { if (drag.current?.timer) clearInterval(drag.current.timer); }, []);
  const update = () => {
    const current = drag.current; if (!current || disabled.current) return;
    const g = geometry.current, y = current.pointer - g.top + g.offset;
    // Insertion indexes belong to the list with the dragged row removed.
    // Its own midpoint must not turn a one-point downward jitter into a swap.
    const neighbors = current.order.filter(id => id !== current.id);
    let target = neighbors.length;
    for (let i = 0; i < neighbors.length; i++) {
      const row = positions.current[neighbors[i]!];
      if (row && y < row.y + row.height / 2) { target = i; break; }
    }
    const from = current.order.indexOf(current.id);
    if (target !== from) {
      const next = [...current.order]; next.splice(from, 1); next.splice(target, 0, current.id);
      current.order = next; setPreview(next);
    }
  };
  const start = (id: string, pointer: number) => {
    if (disabled.current) return;
    viewport.current?.measureInWindow((_x, y, _w, height) => { geometry.current.top = y; geometry.current.height = height; });
    const current = { id, order: ids, pointer, timer: null as ReturnType<typeof setInterval> | null };
    drag.current = current; setPreview(ids); setDragging(id);
    current.timer = setInterval(() => {
      const g = geometry.current, local = current.pointer - g.top;
      const speed = local < 64 ? -10 : local > g.height - 64 ? 10 : 0;
      if (!speed) return;
      const offset = Math.max(0, Math.min(g.content - g.height, g.offset + speed));
      if (offset !== g.offset) { g.offset = offset; scroll.current?.scrollTo({ y: offset, animated: false }); update(); }
    }, 32);
  };
  return {
    order: preview ?? ids, dragging, scroll, viewport, finish,
    /** Wire to the handle's DragHandle. */
    handle: (id: string) => ({ start: (y: number) => start(id, y), update: (y: number) => { if (drag.current) { drag.current.pointer = y; update(); } }, finish }),
    rowLayout: (id: string) => (layout: LayoutRectangle) => { positions.current[id] = layout; },
    viewportProps: { onLayout: (event: { nativeEvent: { layout: LayoutRectangle } }) => { geometry.current.height = event.nativeEvent.layout.height; } },
    scrollProps: {
      scrollEnabled: !dragging, scrollEventThrottle: 16,
      onContentSizeChange: (_width: number, height: number) => { geometry.current.content = height; },
      onScroll: (event: { nativeEvent: { contentOffset: { y: number } } }) => { geometry.current.offset = event.nativeEvent.contentOffset.y; },
    },
  };
}
