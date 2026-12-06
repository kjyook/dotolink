import {
  containsHangul,
  installDisplayLanguage,
  type EnglishCopy,
} from '../components/ui/localization';
import { commonEnglishCopy } from '../components/ui/localization/common-copy.en';
import { englishCopy as shellEnglishCopy } from './copy.en';

/**
 * 영어 모드 테스트 지원. 기능군의 영어 모드 테스트 세 가지에 쓴다.
 * 1. 콘텐츠를 ASCII로 채운 화면을 그려 `koreanStrings`가 비는지 확인한다.
 * 2. 콘텐츠를 UI 문구와 같은 값으로 채워 `displayedStrings`에 원문이 그대로 있는지 확인한다.
 * 3. 같은 동작을 `ko`와 `en`에서 실행해 요청의 method·path·header·body가 같은지 비교한다.
 */

interface TreeElement {
  readonly type: unknown;
  readonly props: Record<string, unknown>;
}

const DISPLAY_PROPS = ['accessibilityLabel', 'accessibilityHint', 'placeholder', 'title'] as const;

/** 공통·shell 사전에 넘긴 feature 사전을 더해 영어 모드를 설치한다. */
export function installEnglishMode(copies: readonly EnglishCopy[] = []): void {
  installDisplayLanguage('en', [commonEnglishCopy, shellEnglishCopy, ...copies]);
}

/** 테스트가 끝나면 호출해 기본 언어로 되돌린다. */
export function restoreKoreanMode(): void {
  installDisplayLanguage('ko');
}

function isElement(node: unknown): node is TreeElement {
  return Boolean(node) && typeof node === 'object' && 'props' in (node as object);
}

/**
 * 함수·class component를 host element까지 펼쳐 실제로 그려질 트리를 만든다. component의
 * hook은 테스트가 평소처럼 mock해 둔 것을 쓴다.
 */
export function expandTree(node: unknown): unknown {
  if (Array.isArray(node)) return node.map(expandTree);
  if (!isElement(node)) return node;
  const { type, props } = node;
  if (typeof type === 'function') {
    const component = type as { prototype?: { render?: unknown } } & ((input: unknown) => unknown);
    if (component.prototype?.render) {
      const Class = type as new (input: unknown) => { render: () => unknown };
      return expandTree(new Class(props).render());
    }
    return expandTree(component(props));
  }
  return { ...node, props: { ...props, children: expandTree(props.children) } };
}

/** 펼친 트리에서 화면과 보조 기술에 표시되는 문자열을 모은다. */
export function displayedStrings(tree: unknown): string[] {
  const found: string[] = [];
  const visit = (node: unknown): void => {
    if (typeof node === 'string') {
      if (node.trim()) found.push(node);
    } else if (typeof node === 'number') found.push(String(node));
    else if (Array.isArray(node)) node.forEach(visit);
    else if (isElement(node)) {
      for (const name of DISPLAY_PROPS) {
        const value = node.props[name];
        if (typeof value === 'string' && value.trim()) found.push(value);
      }
      const value = node.props.accessibilityValue;
      if (value && typeof value === 'object' && typeof (value as { text?: unknown }).text === 'string')
        found.push((value as { text: string }).text);
      visit(node.props.children);
    }
  };
  visit(tree);
  return found;
}

/** 표시 문자열 중 한글이 남은 것. `allowed`는 번역하지 않기로 한 문자열이다. */
export function koreanStrings(tree: unknown, allowed: readonly string[] = []): string[] {
  return displayedStrings(tree).filter((value) => containsHangul(value) && !allowed.includes(value));
}
