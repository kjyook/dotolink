import { beforeEach, describe, expect, it, vi } from 'vitest';

const runtime = vi.hoisted(() => ({
  index: 0,
  slots: [] as any[],
  platform: 'ios',
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState(initial: unknown) {
    const i = runtime.index++;
    if (!(i in runtime.slots)) runtime.slots[i] = initial;
    return [
      runtime.slots[i],
      (value: unknown) => {
        runtime.slots[i] = value;
      },
    ];
  },
  useRef(initial: unknown) {
    const i = runtime.index++;
    if (!(i in runtime.slots)) runtime.slots[i] = { current: initial };
    return runtime.slots[i];
  },
}));
vi.mock('react-native', () => ({
  Modal: 'modal',
  View: 'view',
  Platform: {
    get OS() {
      return runtime.platform;
    },
  },
  StyleSheet: { create: (value: unknown) => value },
}));
vi.mock('./education-sheet-configuration', () => ({
  getOnboardingSheetConfigurationView: () => 'sheet-configuration',
}));
import { EducationModal } from './education-modal';

function fixture() {
  let props = {
    stage: 'share' as 'share' | 'notification',
    sheetHeight: 660,
    reducedMotion: false,
    visible: true,
    children: 'share video',
    onDismiss: vi.fn(),
    onShow: vi.fn(),
  };
  return {
    dismissed: props.onDismiss,
    shown: props.onShow,
    render(patch: Partial<typeof props> = {}) {
      props = { ...props, ...patch };
      runtime.index = 0;
      return EducationModal(props);
    },
  };
}
describe('native onboarding modal handoff', () => {
  beforeEach(() => {
    runtime.index = 0;
    runtime.slots = [];
    runtime.platform = 'ios';
  });
  it('opens share immediately after the initially hidden notification snapshot', () => {
    const f = fixture();
    const idle = f.render({ stage: 'notification', visible: false, children: 'idle state' });
    expect(idle.props.visible).toBe(false);
    // The controller starts with an empty notification snapshot, then admits share.
    // UIKit has never presented anything, so there will be no onDismiss to wait for.
    const opened = f.render({ stage: 'share', visible: true, children: 'share video' });
    expect(opened.props).toMatchObject({
      visible: true,
      transparent: true,
      presentationStyle: 'overFullScreen',
    });
    expect(opened.props.children.props.children[1]).toBe('share video');
    opened.props.onShow({} as never);
    expect(f.shown).toHaveBeenCalledOnce();
    expect(f.dismissed).not.toHaveBeenCalled();
  });
  it('dismisses share content before mounting the single-height notification sheet', () => {
    const f = fixture();
    const initial = f.render();
    expect(initial.props).toMatchObject({
      visible: true,
      transparent: true,
      animationType: 'fade',
    });
    const outgoing = f.render({ stage: 'notification', children: 'notification video' });
    expect(outgoing.props).toMatchObject({ visible: false, presentationStyle: 'overFullScreen' });
    expect(outgoing.props.children.props.pointerEvents).toBe('none');
    expect(outgoing.props.children.props.children[1]).toBe('share video');
    outgoing.props.onShow({} as never);
    expect(f.shown).not.toHaveBeenCalled();
    outgoing.props.onDismiss();
    expect(f.dismissed).not.toHaveBeenCalled();
    const incoming = f.render();
    expect(incoming.props).toMatchObject({
      visible: true,
      transparent: false,
      presentationStyle: 'pageSheet',
      animationType: 'slide',
      allowSwipeDismissal: false,
    });
    expect(incoming.props.children.props.children[0].props.sheetHeight).toBe(660);
    expect(incoming.props.children.props.children[1]).toBe('notification video');
    incoming.props.onShow({} as never);
    expect(f.shown).toHaveBeenCalledOnce();
  });
  it('resumes the same step only after the previous native dismissal', () => {
    const f = fixture();
    f.render().props.onShow({} as never);
    const paused = f.render({ visible: false });
    expect(paused.props.visible).toBe(false);
    expect(f.render({ visible: true }).props.visible).toBe(false);
    paused.props.onDismiss();
    expect(f.render().props.visible).toBe(true);
    expect(f.dismissed).toHaveBeenCalledOnce();
  });
  it('slides the entire notification sheet down before reporting completion', () => {
    const f = fixture();
    f.render({ stage: 'notification', children: 'notification video' });
    const closing = f.render({ stage: 'share', visible: false, children: 'closed state' });
    expect(closing.props).toMatchObject({
      visible: false,
      animationType: 'slide',
      presentationStyle: 'pageSheet',
    });
    expect(closing.props.children.props.children[1]).toBe('notification video');
    expect(f.dismissed).not.toHaveBeenCalled();
    closing.props.onDismiss();
    expect(f.dismissed).toHaveBeenCalledOnce();
  });
  it('can reopen share after a notification sheet has fully closed', () => {
    const f = fixture();
    f.render({ stage: 'notification', children: 'notification video' });
    const closing = f.render({ visible: false });
    closing.props.onDismiss();
    f.render();
    const replay = f.render({ stage: 'share', visible: true, children: 'share replay' });
    expect(replay.props).toMatchObject({ visible: true, presentationStyle: 'overFullScreen' });
    expect(replay.props.children.props.children[1]).toBe('share replay');
    expect(f.dismissed).toHaveBeenCalledOnce();
  });
  it('keeps the same share modal and player content when the system share sheet opens', () => {
    const f = fixture();
    const before = f.render();
    const compact = f.render({ children: 'compact share video' });
    expect(compact.key).toBe(before.key);
    expect(compact.props.visible).toBe(true);
    expect(compact.props.children.props.children[1]).toBe('compact share video');
  });
  it('updates media while backgrounded and honors reduced motion', () => {
    const f = fixture();
    f.render({ stage: 'notification' });
    const paused = f.render({ visible: false, reducedMotion: true, children: 'paused video' });
    expect(paused.props.animationType).toBe('none');
    expect(paused.props.children.props.children[1]).toBe('paused video');
  });
  it('does not wait for iOS dismissal callbacks on other platforms', () => {
    runtime.platform = 'android';
    const f = fixture();
    f.render();
    const next = f.render({ stage: 'notification' });
    expect(next.props).toMatchObject({ visible: true, presentationStyle: 'overFullScreen' });
  });
});
