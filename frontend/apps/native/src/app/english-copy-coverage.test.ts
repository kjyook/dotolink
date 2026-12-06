import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it } from 'vitest';

import { installDisplayLanguage, type EnglishCopy } from '../components/ui/localization';
import { commonEnglishCopy, englishGlossary } from '../components/ui/localization/common-copy.en';
import { englishCopy as shellEnglishCopy } from './copy.en';
import {
  collectKoreanLiterals,
  findConflictingCopy,
  findGlossaryMismatch,
  findMissingCopy,
  isCheckedSource,
  type KoreanLiteral,
} from './english-copy-coverage.test-support';

/** 앱 루트(`frontend/apps/native/`). 아래 경로는 모두 이 루트 기준 상대 경로다. */
const appRoot = new URL('../../', import.meta.url);
const read = (path: string) => readFileSync(new URL(path, appRoot), 'utf8');

function* walk(path: string): Generator<string> {
  let names: string[];
  try {
    names = readdirSync(new URL(path, appRoot));
  } catch {
    return void (yield path);
  }
  for (const name of names) yield* walk(`${path}/${name}`);
}

function literalsUnder(paths: readonly string[]): KoreanLiteral[] {
  return paths.flatMap((path) =>
    [...walk(path)].filter(isCheckedSource).flatMap((file) => collectKoreanLiterals(file, read(file))),
  );
}

const featureSlugs = readdirSync(new URL('src/features', appRoot)).filter((slug) =>
  readdirSync(new URL(`src/features/${slug}`, appRoot)).includes('copy.en.ts'),
);

async function loadFeatureCopy(slug: string): Promise<EnglishCopy> {
  const path = fileURLToPath(new URL(`src/features/${slug}/copy.en.ts`, appRoot));
  const module = (await import(/* @vite-ignore */ path)) as { englishCopy: EnglishCopy };
  return module.englishCopy;
}

afterEach(() => installDisplayLanguage('ko'));

describe('English copy registration', () => {
  const registry = read('src/app/english-copy.ts');

  it('finds the feature dictionaries', () => {
    expect(featureSlugs.length).toBeGreaterThanOrEqual(25);
  });

  it.each(featureSlugs)('%s owns its dictionary and exposes it through the public entry', async (slug) => {
    expect((await loadFeatureCopy(slug)).owner).toBe(slug);
    const entry = read(`src/features/${slug}/index.ts`);
    expect(entry).toContain('export function loadEnglishCopy()');
    expect(entry).toContain("require('./copy.en')");
    expect(registry).toContain(`require('../features/${slug}')`);
  });

  it('registers only dictionaries that exist', () => {
    const registered = [...registry.matchAll(/require\('\.\.\/features\/([a-z-]+)'\)/g)].map((match) => match[1]);
    expect(registered.sort()).toEqual([...featureSlugs].sort());
  });

  it('loads dictionaries lazily so Korean never evaluates them', () => {
    expect(registry).not.toMatch(/^import (?!type )/m);
    for (const slug of featureSlugs) {
      const entry = read(`src/features/${slug}/index.ts`);
      expect(entry).not.toMatch(/from '\.\/copy\.en'/);
    }
  });
});

describe('English copy coverage', () => {
  it('keeps the shell and common dictionaries complete', () => {
    expect(shellEnglishCopy.status).toBe('complete');
    expect(commonEnglishCopy.status).toBe('complete');
  });

  it('has English or a reasoned exclusion for every shell phrase', () => {
    const literals = literalsUnder(['App.tsx', 'src/app', 'src/components']);
    expect(literals.length).toBeGreaterThan(0);
    const missing = findMissingCopy({
      copy: shellEnglishCopy,
      common: commonEnglishCopy,
      literals,
      copyPath: 'src/app/copy.en.ts',
    });
    expect(missing.map((violation) => violation.message)).toEqual([]);
  });

  it.each(featureSlugs)('has English or a reasoned exclusion for every %s phrase once complete', async (slug) => {
    const copy = await loadFeatureCopy(slug);
    const missing = findMissingCopy({
      copy,
      common: commonEnglishCopy,
      literals: copy.status === 'complete' ? literalsUnder([`src/features/${slug}`]) : [],
      copyPath: `src/features/${slug}/copy.en.ts`,
    });
    expect(missing.map((violation) => violation.message)).toEqual([]);
  });

  it('gives every exclusion a reason', async () => {
    const copies = [commonEnglishCopy, shellEnglishCopy, ...(await Promise.all(featureSlugs.map(loadFeatureCopy)))];
    for (const copy of copies)
      for (const [phrase, reason] of Object.entries(copy.excluded ?? {}))
        expect(reason.trim().length, `${copy.owner}: ${phrase}`).toBeGreaterThan(0);
  });

  it('has one English for each Korean phrase across dictionaries', async () => {
    const copies = [commonEnglishCopy, shellEnglishCopy, ...(await Promise.all(featureSlugs.map(loadFeatureCopy)))];
    expect(findConflictingCopy(copies).map((violation) => violation.message)).toEqual([]);
  });

  it('follows the glossary in every dictionary', async () => {
    const copies = [commonEnglishCopy, shellEnglishCopy, ...(await Promise.all(featureSlugs.map(loadFeatureCopy)))];
    expect(findGlossaryMismatch(englishGlossary, copies).map((violation) => violation.message)).toEqual([]);
  });
});

describe('coverage check on synthetic sources', () => {
  const common: EnglishCopy = { owner: 'common', status: 'complete', entries: { 닫기: 'Close' } };
  const source = [
    "import { Text } from '../../components/ui';",
    '// 주석의 한국어는 세지 않는다',
    "type Status = '저장됨' | '대기';",
    'export function Sample({ count, name }: { count: number; name: string }) {',
    "  const label = count > 0 ? `총 ${count}회 방문` : '방문 기록 없음';",
    "  const hint = name + ' 열기';",
    '  return (',
    '    <Text accessibilityLabel="닫기" accessibilityHint={hint}>',
    '      {label} · 장소 {count}곳',
    '    </Text>',
    '  );',
    '}',
  ].join('\n');
  const literals = collectKoreanLiterals('src/features/sample/sample.tsx', source);
  const complete = (entries: EnglishCopy['entries'], excluded?: EnglishCopy['excluded']): EnglishCopy => ({
    owner: 'sample',
    status: 'complete',
    entries,
    excluded,
  });
  const check = (copy: EnglishCopy) =>
    findMissingCopy({ copy, common, literals, copyPath: 'src/features/sample/copy.en.ts' });

  it('collects runtime literals with variable slots and skips comments and types', () => {
    expect(literals.map((literal) => literal.text)).toEqual([
      '총 {0}회 방문',
      '방문 기록 없음',
      '{0} 열기',
      '닫기',
      '{0} · 장소 {1}곳',
    ]);
    expect(literals[0]).toMatchObject({ file: 'src/features/sample/sample.tsx', line: 5 });
  });

  it('fails a complete feature for each unregistered phrase and says where to add it', () => {
    const missing = check(complete({ '총 {0:n}회 방문': 'Visited {0} times', '방문 기록 없음': 'No visits yet' }));
    expect(missing.map((violation) => violation.kind)).toEqual(['missing', 'missing']);
    expect(missing[0]!.message).toContain('src/features/sample/sample.tsx:6 "{0} 열기"');
    expect(missing[0]!.message).toContain('src/features/sample/copy.en.ts');
    expect(missing[1]!.message).toContain('"{0} · 장소 {1}곳"');
  });

  it('passes once every phrase is registered, shared or excluded with a reason', () => {
    const copy = complete(
      {
        '총 {0:n}회 방문': 'Visited {0} times',
        '방문 기록 없음': 'No visits yet',
        '{0} · 장소 {1:n}곳': '{0:t} · {1} places',
      },
      { '{0} 열기': '테스트용 제외' },
    );
    expect(check(copy)).toEqual([]);
  });

  it('fails a fixed phrase that only a broad shared pattern matches', () => {
    // 공통 사전의 `{0} 닫기`·`{0} 빼기`가 맞더라도 결과에 한글이 남으면 누락이다.
    const broad: EnglishCopy = {
      owner: 'common',
      status: 'complete',
      entries: { 닫기: 'Close', '{0} 닫기': 'Close {0:t}', '{0} 빼기': 'Remove {0}' },
    };
    const fixed = collectKoreanLiterals(
      'src/features/sample/fixed.tsx',
      [
        'export function Fixed({ name }: { name: string }) {',
        '  return <Pressable accessibilityLabel="필터 닫기" accessibilityHint="즐겨찾기 빼기" title={`${name} 빼기`} />;',
        '}',
      ].join('\n'),
    );
    expect(fixed.map((literal) => literal.text)).toEqual(['필터 닫기', '즐겨찾기 빼기', '{0} 빼기']);
    const run = (copy: EnglishCopy) =>
      findMissingCopy({ copy, common: broad, literals: fixed, copyPath: 'src/features/sample/copy.en.ts' });

    const missing = run(complete({}));
    expect(missing.map((violation) => violation.kind)).toEqual(['missing', 'missing']);
    expect(missing[0]!.message).toContain('"필터 닫기"');
    expect(missing[1]!.message).toContain('"즐겨찾기 빼기"');
    // 자리 값을 등록하거나 문구 전체를 등록하면 통과한다. 변수 자리 문구는 패턴으로 충분하다.
    expect(run(complete({ 필터: 'Filter', '즐겨찾기 빼기': 'Remove from favorites' }))).toEqual([]);
  });

  it('does not check a pending feature', () => {
    expect(check({ owner: 'sample', status: 'pending', entries: {} })).toEqual([]);
  });

  it('fails when dictionaries give different English for the same Korean', () => {
    const conflicts = findConflictingCopy([
      common,
      complete({ 닫기: 'Dismiss', '{0} 열기': 'Open {0}' }),
      { owner: 'other', status: 'pending', entries: { '{0} 열기': 'Open {0}' } },
    ]);
    expect(conflicts).toHaveLength(1);
    expect(conflicts[0]!.kind).toBe('conflict');
    expect(conflicts[0]!.message).toContain('"닫기"');
    expect(conflicts[0]!.message).toContain('common "Close"');
    expect(conflicts[0]!.message).toContain('sample "Dismiss"');
  });

  it('fails when a phrase with a glossary term does not use the glossary English', () => {
    const mismatches = findGlossaryMismatch({ 보관함: 'Saved' }, [
      complete({ '보관함에서 보기': 'View in library', '보관함 열기': 'Open Saved' }),
    ]);
    expect(mismatches.map((violation) => violation.message)).toEqual([
      'sample 사전의 "보관함에서 보기"는 용어집의 "보관함" → "Saved" 표기를 써야 합니다.',
    ]);
  });

  it('checks the capitalisation of a glossary name but lets a common noun start a sentence', () => {
    const mismatches = findGlossaryMismatch({ 도토링크: 'Dotolink', 도토리: 'acorn' }, [
      complete({
        '도토링크 소개': 'About DotoLink',
        '도토링크 열기': 'Open Dotolink',
        '도토리 모으기': 'Acorns to collect',
      }),
    ]);
    expect(mismatches.map((violation) => violation.message)).toEqual([
      'sample 사전의 "도토링크 소개"는 용어집의 "도토링크" → "Dotolink" 표기를 써야 합니다.',
    ]);
  });
});
