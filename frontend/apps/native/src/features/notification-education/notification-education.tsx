import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import {
  AccessibilityInfo,
  AppState,
  InteractionManager,
  useWindowDimensions,
  findNodeHandle,
  type View,
} from 'react-native';
import type { NativeNotificationRegistrationController } from '../extraction-jobs';
import type { PermissionSettingsPort } from '../app-settings';
import {
  createNotificationEducationController,
  type EducationContext,
} from './education-controller';
import type { NotificationEducationPresentationEvent } from './presentation-lifecycle';
import type { NotificationEducationStore } from './education-store';
import { NotificationEducationSheet } from './notification-education-sheet';

export interface NotificationEducationProps extends Omit<
  EducationContext,
  'foreground' | 'reducedMotion' | 'registration'
> {
  readonly store: NotificationEducationStore;
  /** Manual settings replay ends after sharing and never enters notification education. */
  readonly shareOnly?: boolean;
  readonly androidShareGuide?: boolean;
  readonly registration: NativeNotificationRegistrationController;
  readonly permissions: Pick<PermissionSettingsPort, 'readPushPermission' | 'openSettings'> & {
    readonly openNotificationSettings?: () => Promise<void>;
  };
  readonly onComplete?: () => void;
  readonly canRestoreFocus?: () => boolean;
  readonly onPresentationChange?: (event: NotificationEducationPresentationEvent) => void;
  readonly returnFocusRef: { current: View | null };
}
let shareLifetime = 0;

export function NotificationEducationPresentation(props: NotificationEducationProps) {
  const { height } = useWindowDimensions();
  const shareSheetHeight = Math.min(540, height * 0.56);
  const heightRef = useRef(shareSheetHeight);
  heightRef.current = shareSheetHeight;
  const [sharePrefix] = useState(() => `onboarding-${++shareLifetime}`);
  const latest = useRef(props);
  latest.current = props;
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const [reducedMotion, setReducedMotion] = useState(false);
  const [controller] = useState(() =>
    createNotificationEducationController(props.store, {
      shareOnly: props.shareOnly,
      waitForForegroundAfterShare: props.androidShareGuide,
      permissions: {
        readPushPermission: () => latest.current.permissions.readPushPermission(),
        openSettings: () =>
          latest.current.permissions.openNotificationSettings?.() ??
          latest.current.permissions.openSettings(),
      },
      enable: () => latest.current.registration.enable(),
      share: async (id) => {
        if (latest.current.androidShareGuide) {
          const owner = latest.current.owner;
          const { presentAndroidShareSetup } = await import('../../../modules/pinpop-android-share-setup');
          const current = latestContext.current;
          if (
            !mounted.current || current.owner !== owner || !current.foreground ||
            current.signedOut || !current.authenticated || !current.sessionReady ||
            !current.mapAvailable || !current.supported
          ) throw new Error('Android share setup is no longer active');
          return presentAndroidShareSetup();
        }
        const native = await import('../../../modules/pinpop-share-ingestion');
        return native.presentOnboardingShare(`${sharePrefix}:${id}`, heightRef.current);
      },
      cancelShare: (id) => {
        if (latest.current.androidShareGuide) return;
        void import('../../../modules/pinpop-share-ingestion')
          .then((native) => native.dismissOnboardingShare(`${sharePrefix}:${id}`))
          .catch(() => {});
      },
      onComplete: () => {
        if (latest.current.androidShareGuide) {
          latest.current.onComplete?.();
          return;
        }
        restore.current = latest.current.owner;
        completion.current = latest.current.owner;
      },
    }),
  );
  const snapshot = useSyncExternalStore(
    controller.subscribe,
    controller.getSnapshot,
    controller.getSnapshot,
  );
  const restore = useRef<number | null>(null);
  const completion = useRef<number | null>(null);
  const mounted = useRef(false);
  const nativeOwner = useRef<number | null>(null);
  const context = { ...props, foreground, reducedMotion, registration: props.registration.status };
  const latestContext = useRef(context);
  latestContext.current = context;
  useLayoutEffect(() => {
    controller.update(context);
  }, [
    controller,
    props.owner,
    props.signedOut,
    props.authenticated,
    props.sessionReady,
    props.supported,
    props.mapAvailable,
    props.registration.status,
    foreground,
    reducedMotion,
  ]);
  useEffect(() => {
    mounted.current = true;
    controller.start();
    const state = AppState.addEventListener('change', (value) => {
      const active = value === 'active';
      latestContext.current = { ...latestContext.current, foreground: active };
      // Fence native callbacks immediately, before React commits the next render.
      controller.update(latestContext.current);
      setForeground(active);
    });
    let motionChanged = false;
    const motion = AccessibilityInfo.addEventListener('reduceMotionChanged', (enabled) => {
      motionChanged = true;
      setReducedMotion(enabled);
    });
    void AccessibilityInfo.isReduceMotionEnabled()
      .then((enabled) => {
        if (mounted.current && !motionChanged) setReducedMotion(enabled);
      })
      .catch(() => {});
    return () => {
      mounted.current = false;
      restore.current = null;
      completion.current = null;
      state.remove();
      motion.remove();
      controller.stop();
    };
  }, [controller]);
  const stored = props.store.getSnapshot();
  const lifecycle = !props.supported ? 'not-applicable' :
    nativeOwner.current === props.owner ? snapshot.visible ? 'presenting' : 'dismissing' :
    !stored.readable ? 'unresolved' : snapshot.presentation !== null || stored.marker === 'pending' ? 'waiting' : 'idle';
  useEffect(() => {
    props.onPresentationChange?.({ owner: props.owner, state: lifecycle });
  }, [props.owner, lifecycle, props.onPresentationChange]);
  const id = snapshot.presentation;
  return (
    <NotificationEducationSheet
      snapshot={snapshot}
      androidShareGuide={props.androidShareGuide}
      reducedMotion={reducedMotion}
      shareSheetHeight={shareSheetHeight}
      onSharePreviewReady={() => {
        if (id !== null) controller.sharePreviewReady(id);
      }}
      onShare={() => {
        if (id === null || snapshot.sharePhase !== 'idle') return;
        controller.requestShare(id);
        if (props.androidShareGuide) controller.sharePreviewReady(id);
      }}
      onDismiss={() => {
        if (id === null || !snapshot.visible) return;
        if (snapshot.step === 'notification') restore.current = props.owner;
        controller.dismiss(id);
      }}
      onNativePresentationRequested={() => {
        if (!mounted.current || latest.current.owner !== props.owner) return;
        nativeOwner.current = props.owner;
        latest.current.onPresentationChange?.({ owner: props.owner, state: 'presenting' });
      }}
      onModalDismissed={() => {
        if (!mounted.current || latest.current.owner !== props.owner) return;
        nativeOwner.current = null;
        const currentSnapshot = controller.getSnapshot();
        const currentStored = latest.current.store.getSnapshot();
        latest.current.onPresentationChange?.({ owner: props.owner,
          state: !currentStored.readable ? 'unresolved' :
            currentSnapshot.presentation !== null || currentStored.marker === 'pending' ? 'waiting' : 'idle' });
        if (completion.current !== null) {
          const owner = completion.current;
          completion.current = null;
          if (mounted.current && latest.current.owner === owner) latest.current.onComplete?.();
        }
        if (restore.current === null) return;
        const owner = restore.current;
        restore.current = null;
        InteractionManager.runAfterInteractions(() => {
          const current = latest.current;
          if (
            !mounted.current ||
            current.owner !== owner ||
            !current.mapAvailable ||
            !current.authenticated ||
            !current.sessionReady ||
            AppState.currentState !== 'active' ||
            current.canRestoreFocus?.() === false
          )
            return;
          const tag = findNodeHandle(current.returnFocusRef.current);
          if (tag !== null) AccessibilityInfo.setAccessibilityFocus(tag);
        });
      }}
      onEnable={() => {
        if (id !== null) controller.enable(id);
      }}
      onOpenSettings={() => {
        if (id !== null) controller.openSettings(id);
      }}
      onRetryPermission={() => {
        if (id !== null) controller.retryPermission(id);
      }}
    />
  );
}
