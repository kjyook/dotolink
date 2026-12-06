import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import { MentorDemoPlaceCandidateScreen } from './mentor-demo-place-candidate-screen';

const pin = {
  schemaVersion: 1,
  pinId: 'synthetic-seoul-cafe-01',
  displayName: 'PinPop 테스트 카페',
  origin: 'repository-synthetic',
  markerKind: 'platform-primitive',
  anchor: [126.9784, 37.5665],
  thumbnailAssetId: 'mentor-demo-selected-acorn',
} satisfies MentorDemoMapPinPresentation;

describe('mentor demo selected-place screen', () => {
  it('renders a decorative thumbnail, place-owned label and explicit map return', () => {
    const markup = renderToStaticMarkup(
      <MentorDemoPlaceCandidateScreen
        pin={pin}
        placeholderUrl="/map-theme/default-placeholder.png"
        thumbnailUrl="/map-theme/pinpop-favorite-acorn-painted-v3.png"
        onReturnToMap={() => undefined}
      />,
    );

    expect(markup).toContain('data-testid="mentor-demo-place-candidate"');
    expect(markup).toContain('PinPop 테스트 카페');
    expect(markup).toContain('alt=""');
    expect(markup).toContain('aria-hidden="true"');
    expect(markup).toContain('현재 탭 메모리에만 남으며 저장되지 않습니다');
    expect(markup).toContain('지도로 돌아가기');
    expect(markup).toContain('min-h-11');
  });

  it('keeps heading focus and sequential thumbnail-to-placeholder-to-primitive fallback local', () => {
    const source = readFileSync(
      new URL('./mentor-demo-place-candidate-screen.tsx', import.meta.url),
      'utf8',
    );

    expect(source).toContain('window.requestAnimationFrame(() => headingRef.current?.focus())');
    expect(source).toContain("current === 'selected' ? 'placeholder' : 'primitive'");
    expect(source).not.toMatch(/fetch\(|localStorage|sessionStorage|saveController|onCommit/);
  });
});
