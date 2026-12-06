import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const ASSET_DIR = new URL('../../../assets/pet-companion/', import.meta.url);
const asset = (name: string) => new URL(name, ASSET_DIR);
const BUDGET_BYTES = 4 * 1024 * 1024;

describe('pet companion assets (R14)', () => {
  const files = readdirSync(ASSET_DIR).filter((name) => /\.(webp|png)$/.test(name)).sort();
  const provenance = readFileSync(asset('PROVENANCE.md'), 'utf8');

  it('ships ten pose sprites and one peek image within 4 MiB', () => {
    expect(files).toEqual([
      '01_default.webp', '02_eyes_closed.webp', '03_lifted.webp', '04_sleeping.webp', '05_acorn.webp',
      '06_excited.webp', '07_petted.webp', '08_alert.webp', '09_thinking.webp', '10_greeting.webp', 'peek.png',
    ]);
    const total = files.reduce((sum, name) => sum + statSync(asset(name)).size, 0);
    expect(total).toBeLessThanOrEqual(BUDGET_BYTES);
  });

  it.each(files)('records %s with its exact SHA-256', (name) => {
    const digest = createHash('sha256').update(readFileSync(asset(name))).digest('hex');
    expect(provenance).toContain(`| \`${name}\` | ${statSync(asset(name)).size} | \`${digest}\` |`);
  });

  it('references no remote URL', () => {
    expect(provenance).not.toMatch(/https?:\/\//);
  });
});
