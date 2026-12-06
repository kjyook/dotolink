import { createContext, useContext, useId, useLayoutEffect, type ReactNode } from 'react';
import { View } from 'react-native';

export type NativeMapFooterSlot = (
  owner: string,
  content: ReactNode | null,
  contentHeight?: number,
  minimumContentHeight?: number,
) => void;
/** Layout-only slot: the feature keeps its requester/actions while the library owns positioning. */
export const NativeMapSheetFooterSlot = createContext<NativeMapFooterSlot | null>(null);
export const NativeMapSheetFooterContent = createContext<ReactNode>(null);
export function NativeMapSheetFixedFooter({
  children,
  contentHeight,
  minimumContentHeight,
}: {
  children: ReactNode;
  contentHeight?: number;
  minimumContentHeight?: number;
}) {
  const slot = useContext(NativeMapSheetFooterSlot);
  const owner = useId();
  useLayoutEffect(() => {
    if (!slot) return;
    if (minimumContentHeight === undefined) slot(owner, children, contentHeight);
    else slot(owner, children, contentHeight, minimumContentHeight);
    return () => slot(owner, null);
  }, [slot, owner, children, contentHeight, minimumContentHeight]);
  return slot ? null : (
    <View style={{ position: 'absolute', bottom: 0, left: 0, right: 0 }}>{children}</View>
  );
}
