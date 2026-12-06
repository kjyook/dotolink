'use client';
import { createContext, useContext, type ReactNode } from 'react';
type Actions = Readonly<{ onAnnouncements?: () => void; onSupport?: () => void }>;
const ActionsContext = createContext<Actions>({});
export function MyInfoActionsProvider({
  children,
  ...actions
}: Actions & { readonly children: ReactNode }) {
  return <ActionsContext.Provider value={actions}>{children}</ActionsContext.Provider>;
}
export function useMyInfoActions() {
  return useContext(ActionsContext);
}
