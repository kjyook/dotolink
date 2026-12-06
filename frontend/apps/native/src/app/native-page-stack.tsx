import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, Platform, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import {
  CommonActions,
  NavigationContainer,
  NavigationIndependentTree,
  useNavigationContainerRef,
  usePreventRemove,
  type NavigationState,
} from '@react-navigation/native';
import { createNativeStackNavigator } from '@react-navigation/native-stack';
import type { NativeStackNavigationProp } from '@react-navigation/native-stack';
import type {
  NativePage,
  PageBackPolicy,
  PageNavigation,
  PageStackProps,
} from '../components/layout/page-navigation';

const Stack = createNativeStackNavigator();
const emptyPolicy: PageBackPolicy = { onBack: () => undefined, disabled: true };

export function NativeStackPage({
  page,
  active,
  top,
  navigation,
  policies,
  disposeAfterPop,
}: {
  page: NativePage;
  active: boolean;
  top: boolean;
  navigation: NativeStackNavigationProp<Record<string, undefined>>;
  policies: Map<string, PageBackPolicy>;
  disposeAfterPop?: (dispose: () => void) => void;
}) {
  const [policy, setPolicy] = useState<PageBackPolicy>(emptyPolicy);
  const current = useRef({ active, top, policy });
  const requested = useRef(false);
  const confirmation = useRef(0);
  current.current = { active, top, policy };
  const [port] = useState<PageNavigation>(() => ({
    disposeAfterPop,
    requestBack: () => {
      const value = current.current;
      if (value.active && value.top && !value.policy.disabled && !requested.current) {
        requested.current = true;
        navigation.goBack();
      }
    },
    setPolicy: (next) => {
      policies.set(page.id, next);
      setPolicy(next);
      // Keep the last decision through onDismissed -> router state notification.
      // The owning stack drops it when the domain projection commits the removal.
      return () => undefined;
    },
  }));
  usePreventRemove(top && (!active || !!policy.disabled || !!policy.guarded), ({ data }) => {
    const value = current.current;
    if (!value.active || !value.top || value.policy.disabled) {
      requested.current = false;
      return;
    }
    requested.current = true;
    const attempt = ++confirmation.current;
    value.policy.confirmBack?.(
      (commit) => {
        if (attempt !== confirmation.current) return;
        const accepted = current.current;
        if (!accepted.active || !accepted.top || accepted.policy.disabled) {
          requested.current = false;
          confirmation.current++;
          return;
        }
        policies.set(page.id, { ...accepted.policy, onBack: commit });
        navigation.dispatch(data.action);
      },
      () => {
        if (attempt === confirmation.current) {
          requested.current = false;
          confirmation.current++;
        }
      },
    );
  });
  useEffect(() => {
    navigation.setOptions({ gestureEnabled: top && active && !policy.disabled });
  }, [navigation, active, top, policy.disabled]);
  useEffect(() => {
    current.current.active = active;
    if (!active) {
      requested.current = false;
      confirmation.current++;
    }
    return () => {
      current.current.active = false;
      requested.current = false;
      confirmation.current++;
    };
  }, [active]);
  return (
    <View style={{ flex: 1 }} onAccessibilityEscape={port.requestBack}>
      {page.render(port)}
    </View>
  );
}

/** Each host projects one feature's accepted page lineage; it owns no domain history. */
export function IOSPageStack({ pages, active: visible }: PageStackProps) {
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const active = visible && foreground;
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) =>
      setForeground(state === 'active'),
    );
    return () => subscription.remove();
  }, []);
  const ref = useNavigationContainerRef();
  const [ready, setReady] = useState(false);
  const [policies] = useState(() => new Map<string, PageBackPolicy>());
  const desired = useRef(pages);
  desired.current = pages;
  const activeRef = useRef(active);
  activeRef.current = active;
  const mounted = useRef(true);
  const disposals = useRef(new Map<string, () => void>());
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      policies.clear();
      for (const dispose of disposals.current.values()) dispose();
      disposals.current.clear();
    };
  }, [policies]);
  const committed = useRef<string | null>(null);
  const observed = useRef<readonly string[]>([pages[0]!.id]);
  const appeared = useRef(new Set<string>());
  const pendingPop = useRef<{ id: string; parent: string } | null>(null);
  const finishPop = () => {
    const pop = pendingPop.current;
    if (
      !pop ||
      !mounted.current ||
      !activeRef.current ||
      !appeared.current.has(pop.parent) ||
      desired.current.at(-1)?.id !== pop.id
    )
      return;
    pendingPop.current = null;
    policies.get(pop.id)?.onBack();
    disposals.current.get(pop.id)?.();
    disposals.current.delete(pop.id);
  };
  const lineage = pages.map((page) => page.id).join('|');
  const reconcile = useCallback(() => {
    if (!ref.isReady()) return;
    const wanted = desired.current.map((page) => page.id);
    const state = ref.getRootState();
    if (!state) return;
    if (state.routes.map((route) => route.name).join('|') !== wanted.join('|')) {
      ref.dispatch(
        CommonActions.reset({
          index: wanted.length - 1,
          routes: wanted.map((name) => ({
            name,
            key: state.routes.find((route) => route.name === name)?.key,
          })),
        }),
      );
    }
  }, [ref]);
  useEffect(() => {
    if (!ready) return;
    committed.current = null;
    reconcile();
    for (const id of policies.keys())
      if (!pages.some((page) => page.id === id)) policies.delete(id);
    for (const [id, dispose] of disposals.current)
      if (!pages.some((page) => page.id === id)) {
        dispose();
        disposals.current.delete(id);
      }
  }, [ready, lineage, policies, reconcile]);
  useEffect(() => {
    if (active) finishPop();
  }, [active]);
  const onStateChange = (state: NavigationState | undefined) => {
    if (!state || !mounted.current) return;
    const before = observed.current;
    observed.current = state.routes.map((route) => route.name);
    const wanted = desired.current;
    const previous = wanted.at(-1);
    // Only a completed single native pop may ask the feature to commit Back.
    // Gesture start/progress/cancel never changes the router's route list.
    if (
      previous &&
      before.length === wanted.length &&
      before.every((name, index) => name === wanted[index]?.id) &&
      state.routes.length === wanted.length - 1 &&
      state.routes.every((route, index) => route.name === wanted[index]?.id) &&
      committed.current !== previous.id
    ) {
      committed.current = previous.id;
      pendingPop.current = { id: previous.id, parent: state.routes.at(-1)!.name };
      finishPop();
    }
  };
  return (
    <NavigationIndependentTree>
      <NavigationContainer
        ref={ref}
        onReady={() => {
          setReady(true);
          reconcile();
        }}
        onStateChange={onStateChange}
      >
        <Stack.Navigator
          initialRouteName={pages[0]!.id}
          screenListeners={({ route }) => ({
            transitionStart: () => {
              appeared.current.delete(route.name);
            },
            gestureCancel: () => {
              appeared.current.delete(route.name);
            },
            transitionEnd: (event) => {
              // The removed route is no longer in the navigator's listener lookup.
              // The retained parent's native onAppear is the completion signal.
              if (!event.data.closing) {
                appeared.current.add(route.name);
                finishPop();
              }
            },
          })}
          screenOptions={{
            headerShown: false,
            fullScreenGestureEnabled: false,
            animation: 'default',
            contentStyle: { backgroundColor: nativeLightTokens.color.canvas },
            freezeOnBlur: false,
          }}
        >
          {pages.map((page, index) => (
            <Stack.Screen key={page.id} name={page.id}>
              {({ navigation }) => (
                <NativeStackPage
                  page={page}
                  active={active}
                  top={index === pages.length - 1 && index > 0}
                  navigation={navigation}
                  policies={policies}
                  disposeAfterPop={(dispose) => {
                    const removing =
                      mounted.current &&
                      desired.current.at(-1)?.id === page.id &&
                      !ref.getRootState()?.routes.some((route) => route.name === page.id);
                    if (removing && committed.current !== page.id)
                      disposals.current.set(page.id, dispose);
                    else if (removing && pendingPop.current?.id === page.id)
                      disposals.current.set(page.id, dispose);
                    else dispose();
                  }}
                />
              )}
            </Stack.Screen>
          ))}
        </Stack.Navigator>
      </NavigationContainer>
    </NavigationIndependentTree>
  );
}

export function NativePageStack(props: PageStackProps) {
  // Android keeps its existing BackHandler and presentation behavior.
  if (Platform.OS !== 'ios')
    return (
      <View style={{ flex: 1 }}>
        {props.pages.map((page, index) => (
          <View
            key={page.id}
            style={
              index === 0
                ? { flex: 1 }
                : { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0 }
            }
          >
            {page.render()}
          </View>
        ))}
      </View>
    );
  return <IOSPageStack {...props} />;
}
