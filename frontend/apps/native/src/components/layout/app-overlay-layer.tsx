import {
  createContext,
  Fragment,
  useCallback,
  useContext,
  useId,
  useLayoutEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import { StyleSheet, View } from 'react-native';

type OverlayPort = {
  put(owner: string, content: ReactNode): void;
  remove(owner: string): void;
};
const OverlayContext = createContext<OverlayPort | null>(null);

/** Nonmodal app overlays stay in the app's normal view hierarchy. UIKit modals,
 * activity sheets and permission prompts therefore always render above them. */
export function AppOverlayLayerProvider({ children, testID }: { children: ReactNode; testID?: string }) {
  const [entries, setEntries] = useState<ReadonlyMap<string, ReactNode>>(() => new Map());
  const put = useCallback((owner: string, content: ReactNode) => {
    setEntries((old) => {
      if (old.get(owner) === content) return old;
      const next = new Map(old);
      next.set(owner, content);
      return next;
    });
  }, []);
  const remove = useCallback((owner: string) => {
    setEntries((old) => {
      if (!old.has(owner)) return old;
      const next = new Map(old);
      next.delete(owner);
      return next;
    });
  }, []);
  const port = useMemo(() => ({ put, remove }), [put, remove]);
  return (
    <OverlayContext.Provider value={port}>
      <View style={styles.root} testID={testID}>
        {children}
        <View testID={testID ? `${testID}-layer` : 'app-overlay-layer'} pointerEvents="box-none" style={styles.layer}>
          {Array.from(entries, ([owner, content]) => (
            <Fragment key={owner}>{content}</Fragment>
          ))}
        </View>
      </View>
    </OverlayContext.Provider>
  );
}

export function AppOverlayPortal({ children }: { children: ReactNode }) {
  const port = useContext(OverlayContext);
  const owner = useId();
  useLayoutEffect(() => {
    port?.put(owner, children);
  }, [port, owner, children]);
  useLayoutEffect(() => () => port?.remove(owner), [port, owner]);
  return port ? null : (
    <View pointerEvents="box-none" style={styles.layer}>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  layer: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0, zIndex: 100 },
});
