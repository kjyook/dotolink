import { containsHangul, translateChildren, translateText } from '../../components/ui/localization';

/**
 * 보관함·상세·지도 기능군의 영어 모드 테스트 지원. 이 기능군의 component 테스트는 공통 `Text`를
 * host 문자열로 대신하므로, 여기서 `Text`가 하는 일(`translate`가 false가 아니면 children을 번역)을
 * 그대로 적용해 실제로 화면과 보조 기술에 표시될 문자열을 모은다.
 */
interface TreeElement {
  readonly type: unknown;
  readonly props: Record<string, unknown>;
}

const DISPLAY_PROPS = ['accessibilityLabel', 'accessibilityHint', 'placeholder', 'title'] as const;

const isElement = (node: unknown): node is TreeElement =>
  Boolean(node) && typeof node === 'object' && 'props' in (node as object);

export interface ShownOptions {
  /** 공통 `Text`를 대신한 host 이름. */
  readonly textHosts: readonly string[];
  /** 문자열을 받아 `Text`로 그리는 공용 컴포넌트를 host로 대신했을 때, 그 문자열 prop 이름. */
  readonly translatedProps?: readonly string[];
}

/** 트리에서 화면과 보조 기술에 표시될 문자열을 모은다. */
export function shownStrings(tree: unknown, options: ShownOptions): string[] {
  const found: string[] = [];
  const push = (value: unknown) => {
    if (typeof value === 'string' && value.trim()) found.push(value);
    else if (typeof value === 'number') found.push(String(value));
  };
  const visit = (node: unknown): void => {
    if (typeof node === 'string' || typeof node === 'number') return push(node);
    if (Array.isArray(node)) return node.forEach(visit);
    if (!isElement(node)) return;
    for (const name of DISPLAY_PROPS) push(node.props[name]);
    for (const name of options.translatedProps ?? []) {
      const value = node.props[name];
      if (typeof value === 'string') push(node.props.translate === false ? value : translateText(value));
    }
    const value = node.props.accessibilityValue;
    if (value && typeof value === 'object') push((value as { text?: unknown }).text);
    const actions = node.props.accessibilityActions;
    if (Array.isArray(actions)) for (const action of actions) push((action as { label?: unknown }).label);
    const text = options.textHosts.includes(node.type as string);
    visit(
      text && node.props.translate !== false
        ? translateChildren(node.props.children as never)
        : node.props.children,
    );
  };
  visit(tree);
  return found;
}

/** 서버 응답이나 fixture에 든 한글 문자열. 장소 이름·주소·설명 같은 콘텐츠다. */
export function hangulValues(data: unknown): string[] {
  const found = new Set<string>();
  const visit = (value: unknown): void => {
    if (typeof value === 'string') {
      if (containsHangul(value)) found.add(value);
    } else if (Array.isArray(value)) value.forEach(visit);
    else if (value && typeof value === 'object') Object.values(value).forEach(visit);
  };
  visit(data);
  // 긴 값부터 지워야 짧은 값이 긴 값의 일부를 먼저 지우지 않는다.
  return [...found].sort((left, right) => right.length - left.length);
}

/** 콘텐츠를 지운 뒤에도 한글이 남은 표시 문자열. 번역되지 않은 UI 문구다. */
export function untranslated(strings: readonly string[], content: readonly string[]): string[] {
  return strings.filter((value) =>
    containsHangul(content.reduce((rest, part) => rest.split(part).join(''), value)),
  );
}

/** 표시 문자열 중 `value`와 정확히 같은 것의 개수. */
export function countOf(strings: readonly string[], value: string): number {
  return strings.filter((shown) => shown === value).length;
}
