import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

/**
 * 진입·저장 흐름 기능군의 `Text` 밖 표시 지점이 번역 함수를 거치는지 소스로 확인한다. 누락 검사는
 * 사전에 문구가 있는지만 보고, 그 문구를 그리는 곳이 번역 함수를 부르는지는 보지 못한다.
 */
const FEATURES = [
  'announcements',
  'app-launch',
  'app-settings',
  'app-update',
  'auth',
  'coming-soon',
  'extraction-jobs',
  'my-info',
  'notification-education',
  'notifications',
  'place-candidate-selection',
  'product-analytics',
  'share-intent',
  'share-tutorial',
  'support',
  'url-preview',
] as const;
/** 제외 목록에 사유를 적고 번역하지 않는 화면. */
const UNTRANSLATED_FILES = [
  'share-tutorial/share-tutorial-review-harness.tsx',
  'notification-education/android-share-pin-preview.tsx',
];
/** 개발 빌드에서만 그려지는 URL Preview fixture 선택 영역의 문구. */
const UNTRANSLATED_LITERALS = ['실제 API의 provider default-off 상태를 확인합니다.'];
const DISPLAY_ATTRIBUTES = ['accessibilityLabel', 'accessibilityHint', 'placeholder'];
/** 받은 label과 hint를 스스로 번역하는 공용 컴포넌트. 호출하는 쪽은 원문을 넘긴다. */
const SELF_TRANSLATING = ['Toast', 'TransientToast', 'NoticeToast'];
const ANNOUNCE = ['announceForAccessibility', 'announceForAccessibilityWithOptions'];
const HANGUL = /[ㄱ-ㆎ가-힣]/;

const featuresRoot = fileURLToPath(new URL('../', import.meta.url));

function sources(path: string): string[] {
  let names: string[];
  try {
    names = readdirSync(path);
  } catch {
    // 디렉터리가 아니면 파일이다.
    return /\.tsx?$/.test(path) && !/(\.test\.|fixture|test-support|copy\.en\.ts$)/.test(path) ? [path] : [];
  }
  return names.flatMap((name) => sources(`${path}/${name}`));
}

/** 식 안의 한국어 문자열 리터럴 중 `translateText(...)` 호출 밖에 있는 것. */
function untranslatedLiterals(node: ts.Node, found: string[] = [], inside = false): string[] {
  const translated =
    inside ||
    (ts.isCallExpression(node) && ts.isIdentifier(node.expression) && node.expression.text === 'translateText');
  if (
    !translated &&
    (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node) || ts.isTemplateHead(node) ||
      ts.isTemplateMiddle(node) || ts.isTemplateTail(node)) &&
    HANGUL.test(node.text)
  )
    found.push(node.text);
  ts.forEachChild(node, (child) => void untranslatedLiterals(child, found, translated));
  return found;
}

function violations(): string[] {
  const found: string[] = [];
  for (const feature of FEATURES) {
    for (const path of sources(`${featuresRoot}${feature}`)) {
      const file = path.slice(featuresRoot.length);
      if (UNTRANSLATED_FILES.includes(file)) continue;
      const tree = ts.createSourceFile(path, readFileSync(path, 'utf8'), ts.ScriptTarget.Latest, true);
      const report = (node: ts.Node, kind: string, values: readonly string[]) => {
        for (const value of values) {
          if (UNTRANSLATED_LITERALS.includes(value)) continue;
          const { line } = tree.getLineAndCharacterOfPosition(node.getStart(tree));
          found.push(`${file}:${line + 1} ${kind} "${value}"`);
        }
      };
      const visit = (node: ts.Node): void => {
        if (
          ts.isJsxAttribute(node) &&
          DISPLAY_ATTRIBUTES.includes(node.name.getText(tree)) &&
          node.initializer &&
          !SELF_TRANSLATING.includes(node.parent.parent.tagName.getText(tree))
        )
          report(node, node.name.getText(tree), untranslatedLiterals(node.initializer));
        if (ts.isCallExpression(node)) {
          const callee = node.expression;
          const name = ts.isPropertyAccessExpression(callee) ? callee.name.text : ts.isIdentifier(callee) ? callee.text : '';
          const message = node.arguments[0];
          if (ANNOUNCE.includes(name) && message) {
            report(node, name, untranslatedLiterals(message));
            // 변수로 넘기는 안내도 번역 함수를 거쳐야 한다.
            if (ts.isIdentifier(message) || ts.isPropertyAccessExpression(message) || ts.isElementAccessExpression(message))
              report(node, name, [message.getText(tree)]);
          }
        }
        ts.forEachChild(node, visit);
      };
      visit(tree);
    }
  }
  return found;
}

describe('entry and save flow display points', () => {
  it('passes every Korean label, hint, placeholder and VoiceOver announcement through the translate function', () => {
    expect(violations()).toEqual([]);
  });

  it('checks the feature sources it claims to check', () => {
    const files = FEATURES.flatMap((feature) => sources(`${featuresRoot}${feature}`));
    expect(files.length).toBeGreaterThan(150);
    expect(files.some((path) => path.endsWith('place-candidate-selection/place-candidate-selection-app.tsx'))).toBe(true);
  });
});
