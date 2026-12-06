import {afterEach, describe, expect, it, vi} from 'vitest';
vi.mock('react-native', () => ({Pressable: 'button', View: 'view', StyleSheet: {create: (value: unknown) => value}}));
vi.mock('../../components/ui', () => ({Text: 'text'}));
vi.mock('../../components/ui/dp-icon', () => ({DpIcon: 'dp-icon'}));
import {mountReact} from '../app-launch/react-mount.test-support';
import {PlaceInformationSources} from './place-information-sources';
import type {NativeInformationSource} from './native-detail-presentation';
const source: NativeInformationSource = {id: 'https://blog.naver.com', label: '네이버 블로그', domain: 'blog.naver.com', items: ['주차', '운영시간'], checkedOn: '2026-10-17'};
const mounts: ReturnType<typeof mountReact>[] = [];
afterEach(() => {mounts.splice(0).forEach(mount => mount.unmount());vi.restoreAllMocks();});
const mount = () => {const value = mountReact(); mounts.push(value); return value;};
const button = (view: ReturnType<typeof mount>) => view.all().find(node => node.type === 'button')!;
const text = (view: ReturnType<typeof mount>) => view.all().filter(node => node.type === '#text').map(node => node.props.text).join('|');
const press = (view: ReturnType<typeof mount>) => view.flush(() => (button(view).props.onPress as () => void)());
describe('real React source disclosure identity and interaction', () => {
  it('starts collapsed, exposes correct accessibility and expands in place without IO', () => {
    const fetch = vi.spyOn(globalThis, 'fetch');const view = mount();
    view.render(<PlaceInformationSources sources={[source]} contextKey="card:epoch:profile:generation" />);
    expect(button(view).props.accessibilityRole).toBe('button');expect(button(view).props.accessibilityState).toEqual({expanded: false});
    expect(button(view).props.accessibilityLabel).toBe('정보 출처 펼치기');expect(button(view).props.style).toMatchObject({minHeight: 44});
    expect(text(view)).not.toContain('blog.naver.com');
    expect(view.all().some(node => node.type === 'dp-icon' && node.props.name === 'chevron')).toBe(true);
    press(view);expect(button(view).props.accessibilityState).toEqual({expanded: true});expect(button(view).props.accessibilityLabel).toBe('정보 출처 접기');
    expect(text(view)).toContain('네이버 블로그|blog.naver.com');expect(text(view)).toContain('참고 항목: ');expect(text(view)).toContain('주차 · 운영시간');expect(text(view)).toContain('2026-10-17');
    press(view);expect(text(view)).not.toContain('blog.naver.com');expect(fetch).not.toHaveBeenCalled();
  });
  it('preserves ordinary renders and resets the keyed disclosure for every real context change', () => {
    const view = mount();view.render(<PlaceInformationSources sources={[source]} contextKey="a:1:naver:1" />);press(view);
    view.render(<PlaceInformationSources sources={[{...source}]} contextKey="a:1:naver:1" />);expect(button(view).props.accessibilityState).toEqual({expanded: true});
    for (const key of ['b:1:naver:1', 'b:2:naver:1', 'b:2:legacy:1', 'b:2:legacy:2']) {
      view.render(<PlaceInformationSources sources={[source]} contextKey={key} />);expect(button(view).props.accessibilityState).toEqual({expanded: false});press(view);
    }
  });
  it('unmounts immediately when sources disappear and cannot restore earlier expansion on return', () => {
    const view = mount();view.render(<PlaceInformationSources sources={[source]} contextKey="a" />);press(view);
    view.render(<PlaceInformationSources sources={[]} contextKey="a" />);expect(view.all()).toHaveLength(1);
    view.render(<PlaceInformationSources sources={[source]} contextKey="a" />);expect(button(view).props.accessibilityState).toEqual({expanded: false});
  });
  it('does not invent dates/items or external actions for a retained legacy title/domain', () => {
    const view = mount();view.render(<PlaceInformationSources sources={[{id: 'legacy', label: '실제 보유 제목', domain: 'example.org', items: [], checkedOn: null}]} contextKey="legacy" />);press(view);
    expect(text(view)).toContain('실제 보유 제목|example.org');expect(text(view)).not.toContain('최근 확인일');expect(text(view)).not.toContain('참고 항목');
    expect(view.all().filter(node => node.props.accessibilityRole === 'link')).toHaveLength(0);
  });
});
