import type { ComponentType, ReactNode } from 'react';
/** App owns native presentation; map retains selection, auth, requests and camera state. */
export interface NativeMapSheetProps {
  children: ReactNode;
  content: ReactNode | null;
  footer?: ReactNode;
  active: boolean;
  /** Retained primary page owns paint; its secondary native page owns input. */
  secondaryPageCovered?: boolean;
  covered?: boolean;
  selected: boolean;
  searching?: boolean;
  presentationRevision: number;
  focusRevision: number | null;
  onPresented: (revision: number, height?: number) => void;
  expanded: boolean;
  collapseRevision: number;
  minimumListHeight?: number;
  onVisibleHeightChange: (height: number) => void;
  onExpandedChange: (expanded: boolean) => void;
  onClose: () => void;
}
export type NativeMapControlPosition = ComponentType<{ children: ReactNode }>;
export type NativeMapSheetComponent = ComponentType<NativeMapSheetProps> & {
  ControlPosition?: NativeMapControlPosition;
};
