'use client';

import { useEffect, useState } from 'react';

/**
 * PP-108 R16. software keyboard를 editable focus와 `visualViewport`의 의미 있는 높이
 * 감소를 함께 사용해 추정합니다.
 *
 * - focus만으로는 숨기지 않습니다. desktop keyboard 사용자가 입력에 focus했다고 해서
 *   navigation이 사라지면 안 되기 때문입니다.
 * - `visualViewport`가 없으면 navigation을 유지합니다.
 * - exact threshold는 구현 세부입니다. viewport 높이의 일정 비율을 쓰면 기기별 keyboard
 *   높이 차이를 threshold 상수 없이 흡수할 수 있습니다.
 */
const MEANINGFUL_HEIGHT_REDUCTION_RATIO = 0.2;

function hasEditableFocus(): boolean {
  const active = document.activeElement;
  if (!(active instanceof HTMLElement)) {
    return false;
  }
  if (active.isContentEditable) {
    return true;
  }
  const tagName = active.tagName;
  if (tagName === 'TEXTAREA') {
    return true;
  }
  if (tagName !== 'INPUT') {
    return false;
  }
  return !(active as HTMLInputElement).readOnly;
}

export function isSoftwareKeyboardVisible(
  editableFocused: boolean,
  viewportHeight: number,
  layoutHeight: number,
): boolean {
  if (!editableFocused) {
    return false;
  }
  if (layoutHeight <= 0) {
    return false;
  }
  const reduction = layoutHeight - viewportHeight;
  return reduction / layoutHeight >= MEANINGFUL_HEIGHT_REDUCTION_RATIO;
}

export function useSoftwareKeyboardVisible(): boolean {
  const [visible, setVisible] = useState(false);

  useEffect(() => {
    const viewport = window.visualViewport;
    if (!viewport) {
      // R16: visualViewport를 쓸 수 없으면 navigation을 유지합니다.
      return;
    }

    const sync = () => {
      setVisible(isSoftwareKeyboardVisible(hasEditableFocus(), viewport.height, window.innerHeight));
    };

    sync();
    viewport.addEventListener('resize', sync);
    document.addEventListener('focusin', sync);
    document.addEventListener('focusout', sync);

    return () => {
      viewport.removeEventListener('resize', sync);
      document.removeEventListener('focusin', sync);
      document.removeEventListener('focusout', sync);
    };
  }, []);

  return visible;
}
