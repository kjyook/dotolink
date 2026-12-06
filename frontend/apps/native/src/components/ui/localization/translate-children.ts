import { Children, cloneElement, isValidElement, type ReactNode } from 'react';

import { containsHangul, displayLanguage, translateText } from './runtime';

const ELEMENT_TOKEN = /<(\d+)\/>/;
const ELEMENT_TOKENS = /<(\d+)\/>/g;

/**
 * `Text`의 children을 표시 언어로 바꾼다. 문자열과 숫자는 이어 붙인 한 문구로 조회하고,
 * 중첩 요소는 `<0/>` 자리로 두어 영어 어순에 맞게 다시 끼운다. 이어 붙인 문구가 사전에 없으면
 * 조각마다 조회한다. `ko`에서는 children을 건드리지 않는다.
 */
export function translateChildren(children: ReactNode): ReactNode {
  if (displayLanguage() !== 'en') return children;
  if (typeof children === 'string') return translateText(children);
  if (!Array.isArray(children)) return children;

  const nodes = Children.toArray(children);
  const elements: ReactNode[] = [];
  let template = '';
  let forged = false;
  for (const node of nodes) {
    if (typeof node === 'string' || typeof node === 'number') {
      const text = String(node);
      if (ELEMENT_TOKEN.test(text)) forged = true;
      template += text;
    } else {
      template += `<${elements.length}/>`;
      elements.push(node);
    }
  }
  if (!containsHangul(template)) return children;

  const translated = forged ? template : translateText(template);
  if (translated !== template) return elements.length === 0 ? translated : weave(translated, elements);

  // 문구 전체가 사전에 없으면 조각을 각각 조회한다. 식 하나가 통째로 UI 문구인 경우를 잡는다.
  let changed = false;
  const parts = nodes.map((node) => {
    if (typeof node !== 'string') return node;
    const part = translateText(node);
    if (part !== node) changed = true;
    return part;
  });
  return changed ? parts : children;
}

function weave(translated: string, elements: readonly ReactNode[]): ReactNode[] {
  const output: ReactNode[] = [];
  let cursor = 0;
  ELEMENT_TOKENS.lastIndex = 0;
  for (let match = ELEMENT_TOKENS.exec(translated); match; match = ELEMENT_TOKENS.exec(translated)) {
    if (match.index > cursor) output.push(translated.slice(cursor, match.index));
    const element = elements[Number(match[1])];
    if (element !== undefined) {
      output.push(
        isValidElement(element) ? cloneElement(element, { key: `slot-${match[1]}` }) : element,
      );
    }
    cursor = match.index + match[0].length;
  }
  if (cursor < translated.length) output.push(translated.slice(cursor));
  return output;
}
