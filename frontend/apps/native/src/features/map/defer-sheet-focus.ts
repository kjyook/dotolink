import { AccessibilityInfo, findNodeHandle, type View } from 'react-native';

/** Wait for the native tree to commit visibility and labels before sending focus. */
export function deferSheetFocus(target: () => View | null): () => void {
  let active = true;
  let frame = requestAnimationFrame(() => {
    frame = requestAnimationFrame(() => {
      if (!active) return;
      const tag = findNodeHandle(target());
      if (tag !== null) AccessibilityInfo.setAccessibilityFocus(tag);
    });
  });
  return () => {
    active = false;
    cancelAnimationFrame(frame);
  };
}
