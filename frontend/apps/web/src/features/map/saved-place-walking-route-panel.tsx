'use client';

import { useEffect, useRef } from 'react';
import type { SavedPlaceWalkingRouteState } from '@pinpop/shared/saved-place-walking-route';

import { Button, Text } from '../../components/ui';
import type { SavedPlaceWalkingRouteWebSnapshot } from './saved-place-walking-route-runtime';

interface Props {
  readonly snapshot: SavedPlaceWalkingRouteWebSnapshot;
  readonly onConfirmDisclosure: () => void;
  readonly onCancelDisclosure: () => void;
  readonly onRetry: () => void;
  readonly onClear: () => void;
}

function formatDistance(meters: number): string {
  if (meters < 1_000) return `${meters.toLocaleString('ko-KR')}m`;
  return `${(meters / 1_000).toLocaleString('ko-KR', { maximumFractionDigits: 1 })}km`;
}

function formatDuration(seconds: number): string {
  if (seconds === 0) return '약 0분';
  const minutes = Math.max(1, Math.round(seconds / 60));
  if (minutes < 60) return `약 ${minutes.toLocaleString('ko-KR')}분`;
  const hours = Math.floor(minutes / 60);
  const remainder = minutes % 60;
  return remainder === 0 ? `약 ${hours}시간` : `약 ${hours}시간 ${remainder}분`;
}

function failureMessage(route: SavedPlaceWalkingRouteState): string {
  if (route.phase === 'UNAVAILABLE') {
    return '현재 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.';
  }
  if (route.failure?.kind === 'LOCAL') {
    switch (route.failure.reason) {
      case 'PERMISSION_DENIED':
        return '현재 위치 권한이 필요해요. 브라우저 설정을 확인한 뒤 다시 시도해 주세요.';
      case 'POSITION_UNAVAILABLE':
        return '현재 위치를 확인하지 못했어요. 위치 서비스를 확인한 뒤 다시 시도해 주세요.';
      case 'ACQUISITION_DEADLINE':
        return '현재 위치 확인이 오래 걸리고 있어요. 준비되면 다시 시도해 주세요.';
      case 'REQUEST_DEADLINE':
        return '경로 계산이 오래 걸리고 있어요. 잠시 후 다시 시도해 주세요.';
      case 'NETWORK':
        return '네트워크 문제로 경로를 불러오지 못했어요.';
      case 'POSITION_INVALID':
      case 'INVALID_RESPONSE':
        return '경로 정보를 안전하게 확인하지 못했어요.';
    }
  }
  if (route.failure?.kind === 'PROVIDER') {
    switch (route.failure.code) {
      case 'WALKING_ROUTE_NO_PATH':
        return '현재 위치에서 이 장소까지 안내할 도보 경로를 찾지 못했어요.';
      case 'WALKING_ROUTE_NOT_FOUND':
        return '선택한 저장 장소를 찾지 못해 경로를 만들 수 없어요.';
      case 'WALKING_ROUTE_RATE_LIMITED':
        return '길찾기 요청이 많아요. 잠시 후 다시 시도해 주세요.';
      case 'WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED':
        return '현재 카카오맵 도보 길찾기를 사용할 수 없어요. 기존 지도와 저장 장소는 그대로 볼 수 있습니다.';
      case 'WALKING_ROUTE_TEMPORARILY_UNAVAILABLE':
        return '경로 제공자가 잠시 응답하지 않아요. 잠시 후 다시 시도해 주세요.';
      case 'WALKING_ROUTE_REQUEST_INVALID':
      case 'WALKING_ROUTE_INTERNAL_ERROR':
        return '도보 경로를 만들지 못했어요.';
    }
  }
  if (route.failure?.kind === 'RENDER') {
    return '경로를 지도에 표시하지 못했어요. 기존 지도와 저장 장소는 계속 볼 수 있습니다.';
  }
  return '인증을 다시 확인하고 있어요.';
}

function DisclosureDialog({
  storageFailed,
  onConfirm,
  onCancel,
}: {
  readonly storageFailed: boolean;
  readonly onConfirm: () => void;
  readonly onCancel: () => void;
}) {
  const dialogRef = useRef<HTMLElement>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    headingRef.current?.focus({ preventScroll: true });
  }, []);

  return (
    <div
      className="absolute inset-0 z-[90] flex overflow-y-auto bg-black/35 p-4"
      data-walking-route-disclosure-scroll
    >
      <section
        ref={dialogRef}
        className="pp-surface pp-surface--panel m-auto w-full max-w-md rounded-[var(--pp-radius-lg)] p-5 shadow-xl"
        data-pp-surface-variant="panel"
        role="dialog"
        aria-modal="true"
        aria-labelledby="walking-route-disclosure-title"
        onKeyDown={(event) => {
          if (event.key === 'Escape') {
            event.preventDefault();
            onCancel();
            return;
          }
          if (event.key !== 'Tab') return;
          const controls = Array.from(
            dialogRef.current?.querySelectorAll<HTMLElement>('button,[tabindex="0"]') ?? [],
          ).filter((element) => !element.matches(':disabled'));
          const first = controls[0];
          const last = controls.at(-1);
          if (
            event.shiftKey &&
            (document.activeElement === first || document.activeElement === headingRef.current)
          ) {
            event.preventDefault();
            last?.focus();
          } else if (!event.shiftKey && document.activeElement === last) {
            event.preventDefault();
            first?.focus();
          }
        }}
      >
        <h2
          ref={headingRef}
          id="walking-route-disclosure-title"
          className="pp-text pp-text--title"
          data-pp-text-role="title"
          tabIndex={-1}
        >
          현재 위치로 도보 길찾기
        </h2>
        <div className="mt-3 space-y-2 text-[var(--pp-color-content-secondary)]">
          <Text as="p" textRole="body">
            현재 위치와 선택한 장소 위치는 경로 계산을 위해 PinPop 서버와 카카오맵에
            전달됩니다.
          </Text>
          <Text as="p" textRole="caption">
            원격 지도를 사용 중이면 경로에 맞춰 바뀐 화면 영역의 지도 타일 등 리소스 요청을 지도
            제공자가 받을 수 있습니다. PinPop은 이 기능으로 현재 위치나 경로를 새로 저장하지 않으며,
            외부 제공자의 보관 정책은 해당 제공자 정책을 따릅니다.
          </Text>
        </div>
        {storageFailed ? (
          <Text
            as="p"
            className="mt-3 text-[var(--pp-color-error-content)]"
            role="alert"
            textRole="caption"
          >
            안내 확인을 저장하지 못해 위치 권한을 요청하지 않았어요. 브라우저 저장소를 사용할 수
            있게 한 뒤 다시 확인해 주세요.
          </Text>
        ) : null}
        <div className="mt-5 flex flex-wrap justify-end gap-2">
          <Button onClick={onCancel} size="md" variant="secondary">
            취소
          </Button>
          <Button onClick={onConfirm} size="md" variant="primary">
            확인하고 계속
          </Button>
        </div>
      </section>
    </div>
  );
}

export function SavedPlaceWalkingRoutePanel({
  snapshot,
  onConfirmDisclosure,
  onCancelDisclosure,
  onRetry,
  onClear,
}: Props) {
  const route = snapshot.route;
  const visible = route.phase !== 'IDLE';
  const statusRef = useRef<HTMLElement>(null);

  useEffect(() => {
    if (route.phase === 'ACQUIRING' && !snapshot.disclosureOpen) {
      statusRef.current?.focus({ preventScroll: true });
    }
  }, [route.phase, snapshot.disclosureOpen]);

  return (
    <>
      {visible ? (
        <section
          ref={statusRef}
          className="pp-surface pp-surface--panel pp-chrome-panel absolute top-4 left-4 z-40 max-w-[min(22rem,calc(100%-2rem))] rounded-[var(--pp-radius-lg)] px-4 py-3 shadow-md outline-none"
          data-pp-surface-variant="panel"
          aria-live="polite"
          aria-busy={route.phase === 'ACQUIRING' || route.phase === 'REQUESTING'}
          data-walking-route-phase={route.phase}
          tabIndex={-1}
        >
          {route.phase === 'ACQUIRING' ? (
            <>
              <Text as="h2" textRole="label">
                현재 위치 확인 중
              </Text>
              <Text
                as="p"
                className="mt-1 text-[var(--pp-color-content-secondary)]"
                textRole="caption"
              >
                도보 경로를 시작할 위치를 한 번 확인하고 있어요.
              </Text>
            </>
          ) : route.phase === 'REQUESTING' ? (
            <>
              <Text as="h2" textRole="label">
                도보 경로 계산 중
              </Text>
              <Text
                as="p"
                className="mt-1 text-[var(--pp-color-content-secondary)]"
                textRole="caption"
              >
                현재 위치에서 선택한 장소까지의 길을 찾고 있어요.
              </Text>
            </>
          ) : route.phase === 'READY' && route.response !== null ? (
            <>
              <Text as="h2" textRole="label">
                도보 경로
              </Text>
              <Text as="p" className="mt-1" textRole="body">
                {formatDistance(route.response.route.distanceMeters)} ·{' '}
                {formatDuration(route.response.route.durationSeconds)}
              </Text>
              <Text
                as="p"
                className="mt-1 text-[var(--pp-color-content-secondary)]"
                textRole="caption"
              >
                {route.response.route.attribution.displayText}
              </Text>
            </>
          ) : (
            <>
              <Text as="h2" textRole="label">
                도보 길찾기 안내
              </Text>
              <Text
                as="p"
                className="mt-1 text-[var(--pp-color-content-secondary)]"
                textRole="caption"
              >
                {failureMessage(route)}
              </Text>
            </>
          )}
          <div className="mt-3 flex flex-wrap gap-2">
            {route.canRetry ? (
              <Button onClick={onRetry} size="md" variant="primary">
                다시 시도
              </Button>
            ) : null}
            <Button onClick={onClear} size="md" variant="secondary">
              길찾기 종료
            </Button>
          </div>
        </section>
      ) : null}
      {snapshot.disclosureOpen ? (
        <DisclosureDialog
          storageFailed={snapshot.disclosureStorageFailed}
          onConfirm={onConfirmDisclosure}
          onCancel={onCancelDisclosure}
        />
      ) : null}
    </>
  );
}
