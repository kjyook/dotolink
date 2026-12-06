import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

/**
 * 보관함·상세·지도 기능군의 `Text` 밖 표시 지점이 번역 함수를 거치는지 소스로 확인한다. 누락 검사는
 * 사전에 문구가 있는지만 보고, 그 문구를 그리는 곳이 번역 함수를 부르는지는 보지 못한다.
 */
const FEATURES = ['archive', 'map', 'naver-bookmark-import', 'saved-place-card-detail'] as const;
/** 제외 목록에 사유를 적고 번역하지 않는 개발용 화면. */
const UNTRANSLATED_FILES = [
  'map/native-v3-cartography-preview.tsx',
  'saved-place-card-detail/live-enrichment-preview/main.tsx',
  'saved-place-card-detail/live-enrichment-preview/device-main.tsx',
  'saved-place-card-detail/live-enrichment-preview/preview-detail.tsx',
];
/**
 * 지도 상태 안내는 문구를 만들 때 번역하고(`message: translateText(...)`) 그 값을 변수로 넘긴다.
 * 넘기는 줄은 다른 테스트가 원문 그대로 단언하므로 바꾸지 않는다. 파일과 변수 이름이 모두 맞는
 * 호출만 예외다.
 */
const PRETRANSLATED_ANNOUNCEMENTS = ['map/map-validation-screen.tsx message'];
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

/** 파일 안에서 이름별로, 기본값이나 초기값에 있는 번역하지 않은 한국어 문자열. */
function koreanDefaults(tree: ts.SourceFile): Map<string, string[]> {
  const found = new Map<string, string[]>();
  const visit = (node: ts.Node): void => {
    if (
      (ts.isBindingElement(node) || ts.isParameter(node) || ts.isVariableDeclaration(node)) &&
      ts.isIdentifier(node.name) &&
      node.initializer
    ) {
      const literals = untranslatedLiterals(node.initializer);
      if (literals.length > 0) found.set(node.name.text, [...(found.get(node.name.text) ?? []), ...literals]);
    }
    ts.forEachChild(node, visit);
  };
  visit(tree);
  return found;
}

function violations(): string[] {
  const found: string[] = [];
  for (const feature of FEATURES) {
    for (const path of sources(`${featuresRoot}${feature}`)) {
      const file = path.slice(featuresRoot.length);
      if (UNTRANSLATED_FILES.includes(file)) continue;
      const tree = ts.createSourceFile(path, readFileSync(path, 'utf8'), ts.ScriptTarget.Latest, true);
      const defaults = koreanDefaults(tree);
      const report = (node: ts.Node, kind: string, values: readonly string[]) => {
        for (const value of values) {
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
        ) {
          report(node, node.name.getText(tree), untranslatedLiterals(node.initializer));
          // `accessibilityLabel={label}`처럼 이름만 넘길 때, 그 이름의 기본값이나 초기값이 번역하지 않은
          // 한국어면 그대로 표시된다.
          const value = ts.isJsxExpression(node.initializer) ? node.initializer.expression : undefined;
          if (value && ts.isIdentifier(value)) report(node, node.name.getText(tree), defaults.get(value.text) ?? []);
        }
        if (ts.isCallExpression(node)) {
          const callee = node.expression;
          const name = ts.isPropertyAccessExpression(callee) ? callee.name.text : ts.isIdentifier(callee) ? callee.text : '';
          const message = node.arguments[0];
          if (ANNOUNCE.includes(name) && message) {
            report(node, name, untranslatedLiterals(message));
            // 변수로 넘기는 안내도 번역 함수를 거쳐야 한다.
            if (
              !PRETRANSLATED_ANNOUNCEMENTS.includes(`${file} ${message.getText(tree)}`) &&
              (ts.isIdentifier(message) || ts.isPropertyAccessExpression(message) || ts.isElementAccessExpression(message))
            )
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

describe('library, detail and map display points', () => {
  it('passes every Korean label, hint, placeholder and VoiceOver announcement through the translate function', () => {
    expect(violations()).toEqual([]);
  });

  it('reads a Korean default that reaches a label through a bare name', () => {
    const tree = ts.createSourceFile(
      'sample.tsx',
      "function Row({ label = '불러오는 중', hint = translateText('열기') }) { const title = '제목'; return null; }",
      ts.ScriptTarget.Latest,
      true,
    );
    expect([...koreanDefaults(tree)]).toEqual([
      ['label', ['불러오는 중']],
      ['title', ['제목']],
    ]);
  });

  it('checks the feature sources it claims to check', () => {
    const files = FEATURES.flatMap((feature) => sources(`${featuresRoot}${feature}`));
    expect(files.length).toBeGreaterThan(100);
    expect(files.some((path) => path.endsWith('map/saved-place-walking-route-panel.tsx'))).toBe(true);
  });
});
