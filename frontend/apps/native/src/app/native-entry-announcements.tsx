import { useCallback, useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { AppState, type View } from 'react-native';
import {
  AutomaticAnnouncements, type AutomaticAnnouncementSession, type AnnouncementPort,
} from '../features/announcements';
import {
  NotificationEducation, type NotificationEducationProps,
  type NotificationEducationPresentationEvent,
} from '../features/notification-education';
import type { AnnouncementEntryCoordinator } from './announcement-entry-coordinator';

export interface NativeEntryAnnouncementsProps {
  readonly session: AutomaticAnnouncementSession | null;
  readonly entries: AnnouncementEntryCoordinator;
  readonly acceptedLogin: number;
  readonly education: NotificationEducationProps;
  readonly available: boolean;
  readonly port: AnnouncementPort;
  readonly ownsOwner: () => boolean;
  readonly returnFocusRef: { current: View | null };
  readonly onVisibilityChange: (owner: number, visible: boolean) => void;
  readonly flowKey: string;
}
/** One root owns education priority; automatic availability never gates education itself. */
export function NativeEntryAnnouncements(props: NativeEntryAnnouncementsProps) {
  if (!props.session) return <NotificationEducation key={props.flowKey} {...props.education} />;
  return <EnabledEntryAnnouncements {...props} session={props.session} />;
}
function EnabledEntryAnnouncements(props: NativeEntryAnnouncementsProps & { session: AutomaticAnnouncementSession }) {
  const { education, session } = props;
  const latest = useRef(props);
  latest.current = props;
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const [educationState, setEducationState] = useState<(NotificationEducationPresentationEvent & { flow: string }) | null>(null);
  const automatic = useSyncExternalStore(session.controller.subscribe, session.controller.snapshot, session.controller.snapshot);
  useLayoutEffect(() => {
    session.acceptLogin(props.acceptedLogin);
  }, [session, props.acceptedLogin]);
  const history = useSyncExternalStore(education.store.subscribe, education.store.getSnapshot, education.store.getSnapshot);
  const entryInput = { owner: education.signedOut ? null : education.owner,
    ready: education.authenticated && education.sessionReady, acceptedLogin: props.acceptedLogin };
  const entry = props.entries.preview(entryInput);
  useLayoutEffect(() => { props.entries.commit(entryInput); },
    [props.entries, entryInput.owner, entryInput.ready, entryInput.acceptedLogin]);
  useLayoutEffect(() => {
    const current = session.currentContext();
    if (entry !== null && current.owner === entryInput.owner && current.entry === entry
      && session.controller.snapshot().phase !== 'waiting') props.entries.seal(entry);
  }, [props.entries, session, entry, entryInput.owner, automatic.phase]);
  const status = !education.supported ? 'not-applicable' :
    educationState?.owner === education.owner && educationState.flow === props.flowKey ? educationState.state : 'unresolved';
  const educationIdle = status === 'idle' || status === 'not-applicable';
  const educationComplete = !education.supported || (history.readable && history.marker === 'consumed');
  const available = props.available && entryInput.ready && !education.signedOut && educationIdle && educationComplete;
  const context = { owner: entryInput.owner, entry, available, foreground };
  const currentContext = useRef(context);
  currentContext.current = context;
  const lease = useRef<object | null>(null);
  useEffect(() => {
    const token = {}; lease.current = token;
    return () => {
      if (lease.current !== token) return;
      lease.current = null;
      const previousEntry = currentContext.current.entry;
      queueMicrotask(() => {
        if (lease.current === null && previousEntry !== null) props.entries.seal(previousEntry);
      });
    };
  }, [props.entries]);
  useEffect(() => {
    const state = AppState.addEventListener('change', value => {
      const active = value === 'active';
      currentContext.current = { ...currentContext.current, foreground: active };
      session.update(currentContext.current, { request: (request, signal) => latest.current.port.request(request, signal) });
      setForeground(active);
    });
    return () => state.remove();
  }, [session]);
  const onPresentationChange = useCallback((event: NotificationEducationPresentationEvent) => {
    const current = latest.current;
    if (event.owner !== current.education.owner || props.flowKey !== current.flowKey) return;
    setEducationState(previous => previous?.owner === event.owner && previous.state === event.state && previous.flow === props.flowKey
      ? previous : { ...event, flow: props.flowKey });
  }, [props.flowKey]);
  const visible = useCallback((value: boolean) => {
    if (latest.current.education.owner === education.owner)
      latest.current.onVisibilityChange(education.owner, value);
  }, [education.owner]);
  return <>
    <NotificationEducation key={props.flowKey} {...education} onPresentationChange={onPresentationChange}
      canRestoreFocus={() => !session.isPresentationBusy() && session.controller.snapshot().phase !== 'open'
        && latest.current.education.canRestoreFocus?.() !== false} />
    <AutomaticAnnouncements {...context} session={session}
      port={{ request: (request, signal) => latest.current.port.request(request, signal) }}
      ownsOwner={() => latest.current.education.owner === education.owner && latest.current.ownsOwner()}
      returnFocusRef={props.returnFocusRef} onVisibilityChange={visible} />
  </>;
}
