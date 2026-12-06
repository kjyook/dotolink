import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { AccessibilityInfo, AppState, InteractionManager, Platform, findNodeHandle, type View } from 'react-native';
import type { AnnouncementPort } from './model';
import type { AutomaticAnnouncementContext } from './automatic-controller';
import type { AutomaticAnnouncementSession } from './automatic-session';
import { AnnouncementCarousel } from './announcement-carousel';
import { publicationKey } from './publication';

export interface AutomaticAnnouncementsProps extends AutomaticAnnouncementContext {
  readonly session: AutomaticAnnouncementSession;
  readonly port: AnnouncementPort;
  readonly ownsOwner: () => boolean;
  readonly returnFocusRef: { current: View | null };
  readonly onVisibilityChange: (visible: boolean) => void;
}
export function AutomaticAnnouncements(props: AutomaticAnnouncementsProps) {
  const { session } = props;
  const snapshot = useSyncExternalStore(session.controller.subscribe, session.controller.snapshot, session.controller.snapshot);
  const latest = useRef(props);
  latest.current = props;
  const [port] = useState<AnnouncementPort>(() => ({ request: (request, signal) => latest.current.port.request(request, signal) }));
  const [reducedMotion, setReducedMotion] = useState(true);
  const mounted = useRef(false);
  const pendingFocus = useRef<string | null>(null);
  const lastVisible = useRef(false);
  const presented = useRef(false);
  const identity = JSON.stringify([props.owner, props.entry]);
  const renderIdentity = useRef(identity);
  renderIdentity.current = identity;
  const belongs = () => session.currentContext().owner === props.owner && session.currentContext().entry === props.entry;
  const visible = snapshot.visible && belongs() && props.available && props.foreground && props.ownsOwner();
  const publication = snapshot.items[snapshot.index];
  const key = publication ? publicationKey(publication) : '';
  const canAct = () => mounted.current && renderIdentity.current === identity && belongs()
    && latest.current.available && latest.current.foreground && latest.current.ownsOwner()
    && AppState.currentState === 'active';
  useLayoutEffect(() => {
    session.update({ owner: props.owner, entry: props.entry, available: props.available, foreground: props.foreground }, port);
  }, [session, props.owner, props.entry, props.available, props.foreground]);
  useLayoutEffect(() => { props.onVisibilityChange(visible); }, [visible, props.owner, props.onVisibilityChange]);
  useEffect(() => {
    mounted.current = true;
    const detach = session.attach();
    let changed = false;
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', value => {
      changed = true; setReducedMotion(value);
    });
    void AccessibilityInfo.isReduceMotionEnabled().then(value => {
      if (mounted.current && !changed) setReducedMotion(value);
    }).catch(() => {});
    return () => { mounted.current = false; pendingFocus.current = null; subscription.remove(); detach(); };
  }, [session]);
  useLayoutEffect(() => {
    if (lastVisible.current && !visible && snapshot.phase === 'closed') pendingFocus.current = identity;
    if (visible || pendingFocus.current !== identity) pendingFocus.current = null;
    lastVisible.current = visible;
  }, [visible, snapshot.phase, identity]);
  const selected = () => canAct() && key !== ''
    && publicationKey(session.controller.snapshot().items[session.controller.snapshot().index] ?? { id: '', publishedAt: '' }) === key;
  const completeDismissal = () => {
    session.presentationDismissed(identity);
    if (pendingFocus.current !== identity) return;
    pendingFocus.current = null;
    InteractionManager.runAfterInteractions(() => {
      if (!canAct() || session.controller.snapshot().phase !== 'closed') return;
      const handle = findNodeHandle(latest.current.returnFocusRef.current);
      if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
    });
  };
  useEffect(() => {
    // RN 0.86 Modal.onDismiss is iOS-only. Android removes its native dialog
    // when visible=false commits; with animationType=none, restore afterwards
    // through the existing interaction scheduler, retaining the same fences.
    if (Platform.OS !== 'ios' && !visible) completeDismissal();
  }, [visible, snapshot.phase, identity]);
  if (visible) presented.current = true;
  if (!presented.current) return null;
  return <AnnouncementCarousel snapshot={snapshot} visible={visible} reducedMotion={reducedMotion}
    canAct={selected}
    onSelect={index => { if (selected()) session.controller.select(index); }}
    onConfirm={() => { if (selected()) void session.controller.confirm(); }}
    onRetry={() => { if (selected()) session.controller.retryDetail(); }}
    onClose={() => { if (canAct()) session.controller.dismiss(); }}
    onModalShown={() => { if (canAct()) session.presentationShown(identity); }}
    onModalDismissed={completeDismissal} />;
}
