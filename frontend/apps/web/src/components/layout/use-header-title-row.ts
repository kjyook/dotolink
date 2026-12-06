'use client';

import { useEffect, useRef, useState } from 'react';

/** Reflow a heading when its actual text width no longer fits between the controls. */
export function useHeaderTitleRow(sideInset: number, enabled = true) {
  const headerRef = useRef<HTMLElement>(null);
  const measurementRef = useRef<HTMLSpanElement>(null);
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    const header = headerRef.current;
    const measurement = measurementRef.current;
    if (!header || !measurement) return;
    const update = () => {
      setExpanded(
        enabled &&
          (measurement.getBoundingClientRect().height > 24 * 1.3 ||
            measurement.getBoundingClientRect().width >
              Math.max(0, header.getBoundingClientRect().width - sideInset * 2)),
      );
    };
    const observer = new ResizeObserver(update);
    observer.observe(header);
    observer.observe(measurement);
    update();
    return () => observer.disconnect();
  }, [enabled, sideInset]);

  return { headerRef, measurementRef, expanded };
}
