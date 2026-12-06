import { createContext, useContext, useEffect, type ReactNode } from 'react';
import { BackHandler, View } from 'react-native';
import { usePageBack, type PageNavigation } from '../../../components/layout/page-navigation';
import { PlaygroundBackdrop } from './kit';

const BackContext = createContext<() => void>(() => undefined);

/** The page's back action: a native pop on iOS, the session pop elsewhere. */
export function usePlaygroundBack(): () => void {
  return useContext(BackContext);
}

/**
 * Wraps one playground page: village backdrop, the page-stack back policy (iOS swipe and the
 * header button take the same path) and Android hardware Back while this page is on top.
 */
export function PlaygroundPageFrame({
  navigation,
  onBack,
  top,
  dim,
  children,
  testID,
}: {
  navigation?: PageNavigation;
  onBack: () => void;
  top: boolean;
  dim?: number;
  children: ReactNode;
  testID?: string;
}) {
  const back = usePageBack(navigation, { onBack });
  useEffect(() => {
    if (navigation || !top) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onBack();
      return true;
    });
    return () => subscription.remove();
  }, [navigation, top, onBack]);
  return (
    <BackContext.Provider value={back}>
      <View
        style={{ flex: 1 }}
        testID={testID}
        accessibilityElementsHidden={!top}
        importantForAccessibility={top ? 'auto' : 'no-hide-descendants'}
      >
        <PlaygroundBackdrop dim={dim}>{children}</PlaygroundBackdrop>
      </View>
    </BackContext.Provider>
  );
}
