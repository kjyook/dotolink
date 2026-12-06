import ts from 'typescript';

import {
  containsHangul,
  hasEnglish,
  installDisplayLanguage,
  type EnglishCopy,
  type EnglishEntry,
} from '../components/ui/localization';

/** 소스에서 찾은 한국어 리터럴. 변수 자리는 `{0}`, JSX 요소 자리는 `<0/>`로 적는다. */
export interface KoreanLiteral {
  readonly file: string;
  readonly line: number;
  readonly text: string;
}

export interface CoverageViolation {
  readonly kind: 'missing' | 'conflict' | 'glossary';
  readonly message: string;
}

const SAMPLE = '7';
const SLOT = /\{\d+\}/g;
const ELEMENT = /<\d+\/>/;

/** 누락 검사에서 빼는 파일: 테스트, fixture, 테스트 지원 코드와 사전 자신. */
export function isCheckedSource(file: string): boolean {
  if (!/\.tsx?$/.test(file) || file.endsWith('.d.ts')) return false;
  return !/(\.test\.|\.spec\.|\.type-test\.|fixture|test-support|test-helper|copy\.en\.ts$)/.test(file);
}

/** 비테스트 소스 한 파일의 런타임 한국어 리터럴을 모은다. 주석과 타입 위치는 세지 않는다. */
export function collectKoreanLiterals(file: string, source: string): KoreanLiteral[] {
  const kind = file.endsWith('x') ? ts.ScriptKind.TSX : ts.ScriptKind.TS;
  const tree = ts.createSourceFile(file, source, ts.ScriptTarget.Latest, true, kind);
  const found: KoreanLiteral[] = [];
  const record = (node: ts.Node, text: string) => {
    const trimmed = text.trim();
    if (!containsHangul(trimmed.replace(SLOT, ''))) return;
    const { line } = tree.getLineAndCharacterOfPosition(node.getStart(tree));
    found.push({ file, line: line + 1, text: trimmed });
  };

  const isText = (node: ts.Node): node is ts.StringLiteral | ts.NoSubstitutionTemplateLiteral =>
    ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node);
  const isPlus = (node: ts.Node): node is ts.BinaryExpression =>
    ts.isBinaryExpression(node) && node.operatorToken.kind === ts.SyntaxKind.PlusToken;
  const unwrap = (node: ts.Expression): ts.Expression =>
    ts.isParenthesizedExpression(node) ? unwrap(node.expression) : node;

  /** 문자열을 이루는 식을 skeleton 조각으로 편다. 문자열이 아닌 식은 자리 하나가 된다. */
  const pieces = (node: ts.Expression, out: (string | ts.Expression)[]) => {
    const inner = unwrap(node);
    if (isText(inner)) out.push(inner.text);
    else if (isPlus(inner)) {
      pieces(inner.left, out);
      pieces(inner.right, out);
    } else if (ts.isTemplateExpression(inner)) {
      out.push(inner.head.text);
      for (const span of inner.templateSpans) {
        out.push(span.expression);
        out.push(span.literal.text);
      }
    } else out.push(inner);
  };
  const skeleton = (parts: readonly (string | ts.Expression)[]) => {
    let slot = 0;
    return parts.map((part) => (typeof part === 'string' ? part : `{${slot++}}`)).join('');
  };
  const composed = (node: ts.Expression) => {
    const parts: (string | ts.Expression)[] = [];
    pieces(node, parts);
    record(node, skeleton(parts));
    for (const part of parts) if (typeof part !== 'string') visit(part);
  };

  const jsxText = (node: ts.JsxText) =>
    node.text
      .split(/\r?\n/)
      .map((line, index, lines) => {
        let value = line.replace(/\t/g, ' ');
        if (index > 0) value = value.trimStart();
        if (index < lines.length - 1) value = value.trimEnd();
        return value;
      })
      .filter((line) => line.length > 0)
      .join(' ');

  const jsxChildren = (node: ts.JsxElement | ts.JsxFragment) => {
    if (node.children.some((child) => ts.isJsxText(child) && containsHangul(child.text))) {
      let slot = 0;
      let element = 0;
      let text = '';
      for (const child of node.children) {
        if (ts.isJsxText(child)) text += jsxText(child);
        else if (ts.isJsxExpression(child)) {
          if (!child.expression) continue;
          const inner = unwrap(child.expression);
          text += isText(inner) ? inner.text : `{${slot++}}`;
        } else text += `<${element++}/>`;
      }
      record(node, text);
    }
    node.children.forEach((child) => {
      if (!ts.isJsxText(child)) visit(child);
    });
  };

  function visit(node: ts.Node): void {
    if (
      ts.isTypeNode(node) ||
      ts.isInterfaceDeclaration(node) ||
      ts.isTypeAliasDeclaration(node) ||
      ts.isImportDeclaration(node) ||
      ts.isJsxText(node)
    )
      return;
    if (ts.isJsxElement(node)) {
      visit(node.openingElement);
      jsxChildren(node);
      return;
    }
    if (ts.isJsxFragment(node)) return jsxChildren(node);
    if (isPlus(node) || ts.isTemplateExpression(node)) return composed(node);
    if (isText(node)) return record(node, node.text);
    ts.forEachChild(node, visit);
  }
  visit(tree);
  return found;
}

function sample(text: string): string {
  return text.replace(SLOT, SAMPLE);
}

function translated(text: string): boolean {
  return hasEnglish(sample(text));
}

function covered(text: string): boolean {
  if (translated(text)) return true;
  if (!ELEMENT.test(text)) return false;
  // 요소가 섞인 문구는 런타임이 글 조각을 따로 조회하므로 조각이 모두 사전에 있으면 된다.
  return text
    .split(/<\d+\/>/)
    .map((run) => run.trim())
    .filter((run) => containsHangul(run.replace(SLOT, '')))
    .every(translated);
}

/** `complete`인 소유자의 리터럴이 그 사전이나 공통 사전, 제외 목록에 있는지 확인한다. */
export function findMissingCopy(input: {
  readonly copy: EnglishCopy;
  readonly common: EnglishCopy;
  readonly literals: readonly KoreanLiteral[];
  readonly copyPath: string;
}): CoverageViolation[] {
  if (input.copy.status !== 'complete') return [];
  installDisplayLanguage('en', [input.copy, input.common]);
  const excluded = new Set([
    ...Object.keys(input.copy.excluded ?? {}),
    ...Object.keys(input.common.excluded ?? {}),
  ]);
  const violations: CoverageViolation[] = [];
  for (const literal of input.literals) {
    if (excluded.has(literal.text) || covered(literal.text)) continue;
    violations.push({
      kind: 'missing',
      message:
        `${literal.file}:${literal.line} "${literal.text}"의 영어가 없습니다. ` +
        `${input.copyPath}의 entries에 영어를 추가하세요. 번역하지 않는 값이면 excluded에 사유와 함께 넣으세요.`,
    });
  }
  installDisplayLanguage('ko');
  return violations;
}

function rendered(entry: EnglishEntry): string {
  if (typeof entry === 'string') return entry.replace(/\{\d+(?::t)?\}/g, SAMPLE);
  try {
    return entry(Array.from({ length: 10 }, () => SAMPLE));
  } catch {
    return '<throws>';
  }
}

/** 같은 한국어의 영어가 사전마다 다르면 실패시킨다. */
export function findConflictingCopy(copies: readonly EnglishCopy[]): CoverageViolation[] {
  const seen = new Map<string, { owner: string; english: string }>();
  const violations: CoverageViolation[] = [];
  for (const copy of copies) {
    for (const [key, entry] of Object.entries(copy.entries)) {
      const english = rendered(entry);
      const first = seen.get(key);
      if (!first) seen.set(key, { owner: copy.owner, english });
      else if (first.english !== english)
        violations.push({
          kind: 'conflict',
          message:
            `"${key}"의 영어가 사전마다 다릅니다: ${first.owner} "${first.english}", ` +
            `${copy.owner} "${english}". 같은 영어로 맞추거나 사용 지점에서 문구를 구분하세요.`,
        });
    }
  }
  return violations;
}

/**
 * 용어집의 한국어 용어가 들어간 문구는 영어에도 용어집 표기를 써야 한다. 대문자가 있는 표기
 * (`Dotolink`, `My Room`)는 대소문자까지 같아야 하고, 소문자 보통명사(`acorn`)는 문장 첫 글자의
 * 대문자를 허용한다.
 */
export function findGlossaryMismatch(
  glossary: Readonly<Record<string, string>>,
  copies: readonly EnglishCopy[],
): CoverageViolation[] {
  const violations: CoverageViolation[] = [];
  for (const copy of copies) {
    for (const [key, entry] of Object.entries(copy.entries)) {
      const english = rendered(entry);
      for (const [term, expected] of Object.entries(glossary)) {
        const follows = /[A-Z]/.test(expected)
          ? english.includes(expected)
          : english.toLowerCase().includes(expected);
        if (!key.includes(term) || follows) continue;
        violations.push({
          kind: 'glossary',
          message:
            `${copy.owner} 사전의 "${key}"는 용어집의 "${term}" → "${expected}" 표기를 써야 합니다.`,
        });
      }
    }
  }
  return violations;
}
