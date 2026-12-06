import { containsHangul, translateChildren, translateText } from '../../components/ui/localization';

/**
 * 마이룸·놀이터·커뮤니티 기능군의 영어 모드 테스트 지원. 이 기능군의 component 테스트는 React hook 일부와 공통
 * `Text`를 대신한 채 화면 함수를 직접 부른다. 여기서는 화면이 돌려준 트리의 component를 host까지
 * 펼치고, `Text`가 하는 일(`translate`가 false가 아니면 children을 번역)을 그대로 적용해 실제로
 * 화면과 보조 기술에 표시될 문자열을 모은다.
 */
interface TreeElement {
  readonly type: unknown;
  readonly props: Record<string, unknown>;
}

const DISPLAY_PROPS = ['accessibilityLabel', 'accessibilityHint', 'placeholder'] as const;

const isElement = (node: unknown): node is TreeElement =>
  Boolean(node) && typeof node === 'object' && 'props' in (node as object);

export interface ExpandRules {
  /** 글자를 그리지 않는 component(아이콘, 사진)의 함수 이름. 펼치지 않고 버린다. */
  readonly skip: readonly string[];
  /** 테스트에서 부를 수 없는 hook을 쓰는 component를, 같은 글자를 그리는 트리로 바꾸는 함수. */
  readonly replace?: ReadonlyMap<unknown, (props: never) => unknown>;
}

/** 함수 component를 host element까지 펼친다. 펼치다 실패한 component는 이름과 함께 알린다. */
export function expandWith(node: unknown, rules: ExpandRules): unknown {
  if (Array.isArray(node)) return node.map((child) => expandWith(child, rules));
  if (!isElement(node)) return node;
  const { type, props } = node;
  if (typeof type === 'function' && rules.skip.includes(type.name)) return null;
  const replace = rules.replace?.get(type);
  if (replace) return expandWith(replace(props as never), rules);
  if (typeof type === 'function') {
    let rendered: unknown;
    try {
      rendered = (type as (input: unknown) => unknown)(props);
    } catch (error) {
      throw new Error(`cannot expand <${(type as { name?: string }).name || 'anonymous'}>: ${String(error)}`);
    }
    return expandWith(rendered, rules);
  }
  const expanded: Record<string, unknown> = { ...props, children: expandWith(props.children, rules) };
  // 시트의 하단 버튼처럼 children 밖의 prop으로 넘기는 element도 화면에 그려진다.
  for (const [name, value] of Object.entries(props)) {
    if (name !== 'children' && (isElement(value) || Array.isArray(value) && value.some(isElement))) {
      expanded[name] = expandWith(value, rules);
    }
  }
  return { ...node, props: expanded };
}

export interface ShownOptions {
  /** 공통 `Text`를 대신한 host 이름. */
  readonly textHosts: readonly string[];
  /** 받은 문자열을 스스로 번역해 그리는 공용 component를 host로 대신했을 때, 그 문자열 prop 이름. */
  readonly translatedProps?: readonly string[];
}

/** 펼친 트리에서 화면과 보조 기술에 표시될 문자열을 모은다. */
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
    for (const [name, prop] of Object.entries(node.props)) {
      if (name !== 'children' && (isElement(prop) || Array.isArray(prop) && prop.some(isElement))) visit(prop);
    }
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

/** 서버 응답이나 fixture에 든 한글 문자열. 장소 이름·주소·추천 이유 같은 콘텐츠다. */
export function hangulValues(data: unknown): string[] {
  const found = new Set<string>();
  const visit = (value: unknown): void => {
    if (typeof value === 'string') {
      if (containsHangul(value)) found.add(value);
    } else if (Array.isArray(value)) value.forEach(visit);
    else if (value && typeof value === 'object') Object.values(value).forEach(visit);
  };
  visit(data);
  return [...found];
}

/** 콘텐츠를 지운 뒤에도 한글이 남은 표시 문자열. 번역되지 않은 UI 문구다. */
export function untranslated(strings: readonly string[], content: readonly string[]): string[] {
  // 긴 값부터 지워야 짧은 값이 긴 값의 일부를 먼저 지우지 않는다.
  const ordered = [...content].sort((left, right) => right.length - left.length);
  return strings.filter((value) =>
    containsHangul(ordered.reduce((rest, part) => rest.split(part).join(''), value)),
  );
}

/** 표시 문자열 중 `value`와 정확히 같은 것의 개수. */
export function countOf(strings: readonly string[], value: string): number {
  return strings.filter((shown) => shown === value).length;
}
