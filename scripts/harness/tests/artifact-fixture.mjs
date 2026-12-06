import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cpSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// Explicitly exercise the old shape after the template stops emitting it.
export function withDomainReview(source, body) {
  assert.equal((source.match(/^## Domain Review$/gm) || []).length, 0);
  assert.equal((source.match(/^## Implementation Plan$/gm) || []).length, 1);
  const result = source.replace('## Implementation Plan\n', `## Domain Review\n\n${body}\n\n## Implementation Plan\n`);
  assert.equal((result.match(/^## Domain Review$/gm) || []).length, 1);
  assert.ok(result.indexOf('## Domain Impact\n') < result.indexOf('## Domain Review\n'));
  return result;
}

// Small canonical artifacts and their local history; no production feature or commit inputs.
export function createArtifactFixture(source, root, slug = 'artifact-demo', options = {}) {
  mkdirSync(root, { recursive: true });
  const git = (...args) => execFileSync('git', args, { cwd: root, encoding: 'utf8',
    env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1', GIT_AUTHOR_DATE: '2026-09-01T00:10:00Z', GIT_COMMITTER_DATE: '2026-09-01T00:10:00Z' },
    stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  const put = (path, text) => { mkdirSync(dirname(join(root, path)), { recursive: true }); writeFileSync(join(root, path), text); };
  const commit = (message) => { git('add', '-A'); git('-c', 'commit.gpgsign=false', '-c', 'core.hooksPath=/dev/null', 'commit', '-qm', message); return git('rev-parse', 'HEAD'); };
  git('init', '-q', '-b', 'develop'); git('config', 'user.name', 'Artifact Fixture'); git('config', 'user.email', 'artifact@example.invalid');
  for (const path of ['docs/harness/sdd.md', 'docs/specs/README.md', 'docs/specs/templates', 'docs/rules/domains', 'docs/executions/README.md', 'docs/executions/execution.template.md']) {
    mkdirSync(dirname(join(root, path)), { recursive: true }); cpSync(join(source, path), join(root, path), { recursive: true });
  }
  mkdirSync(join(root, 'scripts/harness'), { recursive: true });
  for (const name of readdirSync(join(source, 'scripts/harness'))) {
    if (name !== 'tests') cpSync(join(source, 'scripts/harness', name), join(root, 'scripts/harness', name), { recursive: true });
  }
  const template = (kind) => readFileSync(join(root, `docs/specs/templates/${kind}.template.md`), 'utf8');
  const fields = (text, values) => {
    const split = text.indexOf('\n## ');
    let metadata = text.slice(0, split);
    for (const [key, value] of Object.entries(values)) metadata = metadata.replace(new RegExp(`^${key}: .*`, 'm'), `${key}: ${value}`);
    return metadata + text.slice(split);
  };
  const section = (text, heading, body) => text.replace(new RegExp(`(## ${heading}\\n)[\\s\\S]*?(?=\\n## |$)`), `$1\n${body}\n`);
  function addFeature(feature, { affectedDomain = null, domainReview = null } = {}) {
    const spec = `docs/specs/features/${feature}/spec.md`, work = `docs/specs/features/${feature}/work-items/demo-work.md`;
    let text = fields(template('spec').replaceAll('{{FEATURE_TITLE}}', 'Artifact fixture'), {
      Status: 'Approved', 'Change class': 'contract', Approval: 'Approved', 'Approved by': 'fixture-approver',
      'Approved at': '2026-09-01T00:00:00Z', 'Approval reference': 'synthetic approval', Owner: 'fixture-owner',
      'Related issue': 'Synthetic artifact regression', 'Created at': '2026-09-01T00:00:00Z', 'Feature slug': `\`${feature}\``,
      Surfaces: 'repository', 'Affected domains': 'none', 'Execution approval': 'Not required', 'Execution approved by': 'N/A',
      'Execution approved at': 'N/A', 'Execution scope': 'N/A', 'Execution command': 'N/A', 'Review required': 'verifier+reviewer',
    });
    for (const [heading, body] of Object.entries({
      Intent: 'Validate canonical lifecycle artifacts in a synthetic repository.', Scope: '- A single synthetic Work.',
      'Non-goals': '- Product behavior changes.', Requirements: '- R1. Keep the fixture contract valid.',
      'API / Data / UI Contract': '- The fixture only changes repository documentation.',
      'Domain Impact': 'Domain references:\n- `docs/rules/domains/README.md`\n\nHandoff impact:\n- None: Synthetic repository controls only.\n\nDeviations:\n- None\n\nNo affected domain reason: Synthetic repository controls only.\n\nCBT impact: Not applicable: No product behavior.',
      'Implementation Plan': '- Expected modules/files: README.md\n- Sequence: Update the fixture, then verify it.\n- Contract impact: Repository documentation only.\n- Verification approach: Run real artifact validators.\n- Risks and rollback: Revert the synthetic commit.',
      'Work Items': '- `demo-work`', 'Acceptance Criteria': '- [ ] AC1: Canonical fixture validates.',
      'Verification Plan': 'Validation contract: spec-impact-v1\n\n| Phase | Work ID | Targets |\n| --- | --- | --- |\n| work | demo-work | none |\n| closure | N/A | harness |\n\n- Automated: Run real artifact validators.',
      'Open Decisions': 'Blocking decisions: No\n\n- All fixture choices are settled.',
    })) text = section(text, heading.replaceAll('/', '\\/'), body);
    if (affectedDomain) {
      text = fields(text, { 'Affected domains': affectedDomain });
      text = text.replace('Domain references:\n- `docs/rules/domains/README.md`',
        'Domain references:\n- `docs/rules/domains/README.md`\n- `docs/rules/domains/' + affectedDomain + '.md`')
        .replace('No affected domain reason: Synthetic repository controls only.', 'No affected domain reason: N/A');
    }
    if (domainReview !== null) text = withDomainReview(text, domainReview);
    assert.equal((text.match(/^## Domain Review$/gm) || []).length, domainReview === null ? 0 : 1);
    put(spec, text);
    text = fields(template('work-item').replaceAll('{{WORK_TITLE}}', 'Artifact fixture'), {
      'Feature slug': `\`${feature}\``, 'Work ID': '`demo-work`', Surfaces: 'repository', 'Path scope': 'README.md',
      'Acceptance criteria': 'AC1', Owner: 'fixture-owner',
    });
    for (const [heading, body] of Object.entries({ Scope: '- Update the synthetic README.', 'Merge Safety': '- One independent Work.', 'Verification Plan': '- Run real artifact validators.' })) text = section(text, heading, body);
    put(work, text);
    return { spec, work, review: `docs/specs/features/${feature}/review.md` };
  }
  function implement(feature, approved) {
    const work = `docs/specs/features/${feature}/work-items/demo-work.md`;
    let text = fields(readFileSync(join(root, work), 'utf8'), {
      Status: 'Implemented', 'Approved spec ref': approved, 'Verification base ref': approved,
      'Verification result': 'Pass', 'Verified by': 'fixture-verifier', 'Verified at': '2026-09-01T00:05:00Z',
      'Review result': 'Pass', 'Reviewed by': 'fixture-reviewer', 'Reviewed at': '2026-09-01T00:06:00Z',
    });
    text = section(text, 'Verification Results', 'Result: Pass\n\n- Command: synthetic verification\n  - Result: Pass');
    put(work, section(text, 'Review Results', 'Result: Pass\n\n- Finding: No blocking finding'));
    put('README.md', '# Synthetic implementation\n');
    return commit(`merge ${feature} Work`);
  }
  function close(feature, implementation) {
    const spec = `docs/specs/features/${feature}/spec.md`, work = `docs/specs/features/${feature}/work-items/demo-work.md`;
    let text = fields(readFileSync(join(root, spec), 'utf8'), { Status: 'Reviewed', 'Implementation ref': implementation,
      'Review result': 'Pass', 'Reviewed by': 'fixture-closure-reviewer', 'Reviewed at': '2026-09-01T00:20:00Z' });
    text = text.replace('- [ ] AC1:', '- [x] AC1:');
    text = section(text, 'Verification Results', `Result: Pass\nBase ref: ${implementation}\n\n- Command: synthetic closure verification\n  - Result: Pass`);
    put(spec, section(text, 'Verification Review', 'Verdict: Pass\n\n- AC1: Pass - Synthetic closure evidence.'));
    put(work, fields(readFileSync(join(root, work), 'utf8'), { Status: 'Merged', 'Merged ref': implementation }));
    text = fields(template('review').replaceAll('{{FEATURE_TITLE}}', 'Artifact fixture'), {
      Status: 'Complete', Result: 'Pass', 'Feature slug': `\`${feature}\``, 'Change class': 'contract',
      'Reviewed by': 'fixture-closure-reviewer', 'Reviewed at': '2026-09-01T00:20:00Z', 'Base ref': implementation,
      'Implementation ref': implementation, 'Execution approval checked': 'Not required', 'Execution command checked': 'N/A',
    });
    for (const heading of ['Reviewed Scope', 'Findings', 'Spec Conformance', 'Verification Gaps', 'Residual Risk']) text = section(text, heading, '- Synthetic closure checked with real validators.');
    put(`docs/specs/features/${feature}/review.md`, text);
    return commit(`close ${feature}`);
  }
  const paths = addFeature(slug, options), approved = commit('approve synthetic artifact');
  return { root, ...paths, approved, git, put, commit, addFeature, implement, close };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [source, root, state] = process.argv.slice(2);
  const fixture = createArtifactFixture(source, root);
  if (state === 'reviewed') fixture.close('artifact-demo', fixture.implement('artifact-demo', fixture.approved));
}
