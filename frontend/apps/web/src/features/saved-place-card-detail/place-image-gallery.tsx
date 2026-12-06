/* eslint-disable @next/next/no-img-element */
'use client';
import { useState } from 'react';
import type { PlaceImage } from '@pinpop/shared/place-images';

export function PlaceImageGallery({ images }: { readonly images: readonly PlaceImage[] }) {
  const shown = images.slice(0, 3);
  return <Gallery key={shown.map((image) => image.id).join(':')} images={shown} />;
}
function Gallery({ images }: { readonly images: readonly PlaceImage[] }) {
  const [index, setIndex] = useState(0);
  const [failed, setFailed] = useState<ReadonlySet<string>>(() => new Set());
  const photo = images[index];
  const change = (offset: number) =>
    setIndex((current) => Math.max(0, Math.min(images.length - 1, current + offset)));
  return (
    <section
      aria-label="장소 사진"
      className="w-full bg-[#f1eee7]"
      role="group"
      tabIndex={images.length > 1 ? 0 : undefined}
      onKeyDown={(event) => {
        if (images.length < 2 || !['ArrowLeft', 'ArrowRight'].includes(event.key)) return;
        event.preventDefault();
        change(event.key === 'ArrowLeft' ? -1 : 1);
      }}
    >
      <div className="flex aspect-[4/3] w-full items-center justify-center overflow-hidden">
        {photo !== undefined && !failed.has(photo.id) ? (
          <img
            key={photo.id}
            alt={`${photo.label}, 총 ${images.length}장 중 ${index + 1}번째`}
            className="size-full object-cover"
            loading="lazy"
            decoding="async"
            referrerPolicy="no-referrer"
            width={photo.width}
            height={photo.height}
            src={photo.url}
            onError={() => setFailed((current) => new Set([...current, photo.id]))}
          />
        ) : (
          <img alt="장소 기본 이미지" src="/placeholders/acorn.png" width={80} height={80} />
        )}
      </div>
      {images.length > 1 ? (
        <div className="flex min-h-12 items-center justify-center gap-4 bg-white px-3">
          <button
            aria-label="이전 장소 사진"
            className="min-h-11 min-w-11 rounded-lg px-3 focus-visible:outline-2 disabled:opacity-35"
            disabled={index === 0}
            onClick={() => change(-1)}
            type="button"
          >
            이전
          </button>
          <span aria-live="polite" aria-atomic="true" className="text-sm tabular-nums">
            {index + 1} / {images.length}
          </span>
          <button
            aria-label="다음 장소 사진"
            className="min-h-11 min-w-11 rounded-lg px-3 focus-visible:outline-2 disabled:opacity-35"
            disabled={index === images.length - 1}
            onClick={() => change(1)}
            type="button"
          >
            다음
          </button>
        </div>
      ) : null}
    </section>
  );
}
