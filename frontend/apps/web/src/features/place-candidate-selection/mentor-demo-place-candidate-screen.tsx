'use client';

import { useEffect, useRef, useState } from 'react';
import type { MentorDemoMapPinPresentation } from '@pinpop/shared';

import { Button, Surface, Text } from '../../components/ui';

export function MentorDemoPlaceCandidateScreen({
  pin,
  placeholderUrl,
  thumbnailUrl,
  onReturnToMap,
}: {
  readonly pin: MentorDemoMapPinPresentation;
  readonly placeholderUrl: string;
  readonly thumbnailUrl: string;
  readonly onReturnToMap: () => void;
}) {
  const headingRef = useRef<HTMLHeadingElement>(null);
  const [media, setMedia] = useState<'selected' | 'placeholder' | 'primitive'>('selected');

  useEffect(() => {
    window.requestAnimationFrame(() => headingRef.current?.focus());
  }, []);

  const imageSource = media === 'selected' ? thumbnailUrl : placeholderUrl;

  return (
    <main
      id="main-content"
      className="flex flex-1 flex-col bg-[var(--pp-color-canvas)] px-5 pt-8 pb-24 text-[var(--pp-color-content-primary)]"
      data-testid="mentor-demo-place-candidate"
    >
      <h1
        ref={headingRef}
        className="outline-none focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-[var(--pp-color-focus-ring)]"
        tabIndex={-1}
      >
        <Text as="span" textRole="title">
          찜한 장소
        </Text>
      </h1>
      <Text as="p" className="mt-2 text-[var(--pp-color-content-secondary)]" textRole="body">
        지도에서 선택한 장소를 확인해 보세요.
      </Text>

      <Surface
        as="section"
        aria-labelledby="mentor-demo-selected-place"
        className="mt-7 overflow-hidden rounded-[var(--pp-radius-lg)] p-5"
        variant="panel"
      >
        <div className="flex min-h-44 items-center justify-center rounded-[var(--pp-radius-md)] bg-[var(--pp-color-surface)]">
          {media === 'primitive' ? (
            <span
              aria-hidden="true"
              className="flex h-24 w-24 items-center justify-center rounded-full border-4 border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-primary)] text-3xl font-black text-[var(--pp-color-on-primary)]"
            >
              P
            </span>
          ) : (
            // This image is decorative. The heading below owns the place name.
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={imageSource}
              alt=""
              aria-hidden="true"
              className="h-36 w-36 object-contain"
              onError={() =>
                setMedia((current) => (current === 'selected' ? 'placeholder' : 'primitive'))
              }
            />
          )}
        </div>
        <Text as="h2" id="mentor-demo-selected-place" className="mt-5" textRole="title">
          {pin.displayName}
        </Text>
        <Text as="p" className="mt-2 text-[var(--pp-color-content-secondary)]" textRole="body">
          이 시연 선택은 현재 탭 메모리에만 남으며 저장되지 않습니다.
        </Text>
      </Surface>

      <Button className="mt-6 min-h-11 w-full" onClick={onReturnToMap} size="lg" variant="primary">
        지도로 돌아가기
      </Button>
    </main>
  );
}
