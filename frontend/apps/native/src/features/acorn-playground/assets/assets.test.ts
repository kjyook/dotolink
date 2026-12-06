import { createHash } from 'node:crypto';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const DIR = new URL('./', import.meta.url);
const join = (_dir: URL, name: string) => new URL(name, DIR);
const BUDGET = 4 * 1024 * 1024;

function provenance() {
  const rows = readFileSync(join(DIR, 'PROVENANCE.md'), 'utf8')
    .split('\n')
    .filter((line) => line.startsWith('| `') && /\.(png|svg)`/.test(line));
  return rows.map((line) => {
    const cells = line.split('|').map((cell) => cell.trim().replace(/`/g, ''));
    return { file: cells[1]!, node: cells[2]!, bytes: Number(cells[5]), sha: cells[6]! };
  });
}

describe('acorn playground bundle art', () => {
  it('keeps every bundled PNG listed with its Figma node, size and SHA-256', () => {
    const files = readdirSync(DIR).filter((name) => /\.(png|svg)$/.test(name)).sort();
    const rows = provenance();
    expect(rows.map((row) => row.file).sort()).toEqual(files);
    for (const row of rows) {
      const bytes = readFileSync(join(DIR, row.file));
      expect(row.node).toMatch(/^\d+:\d+$/);
      expect(bytes.byteLength).toBe(row.bytes);
      expect(createHash('sha256').update(bytes).digest('hex')).toBe(row.sha);
    }
  });

  it('stays inside the 4 MiB playground bundle budget', () => {
    const total = readdirSync(DIR)
      .filter((name) => /\.(png|svg)$/.test(name))
      .reduce((sum, name) => sum + statSync(join(DIR, name)).size, 0);
    expect(total).toBeLessThanOrEqual(BUDGET);
  });

  it('requires only bundled files: no remote URLs in the asset module', () => {
    const source = readFileSync(join(DIR, 'index.ts'), 'utf8');
    expect(source).not.toMatch(/https?:\/\//);
  });
});
