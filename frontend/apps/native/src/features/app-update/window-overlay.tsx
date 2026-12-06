import React, { type ReactNode } from 'react';

/** A window-level surface also covers already-presented UIKit modals without unmounting drafts. */
export function PolicyWindowOverlay({ children }: { children: ReactNode }) {
  const { FullWindowOverlay } =
    require('react-native-screens') as typeof import('react-native-screens');
  return (
    <FullWindowOverlay unstable_accessibilityContainerViewIsModal>{children}</FullWindowOverlay>
  );
}
