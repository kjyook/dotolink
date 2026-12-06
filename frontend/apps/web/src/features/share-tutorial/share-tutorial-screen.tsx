'use client';

/* eslint-disable @next/next/no-img-element -- tutorial media is repository-owned and byte-identical to Native. */

import { useCallback, useEffect, useReducer, useRef, useState, type ReactNode } from 'react';
import { INITIAL_SHARE_TUTORIAL_STATE, reduceShareTutorial } from '@pinpop/shared';
import { createBrowserShareTutorialHistoryAuthority } from './share-tutorial-history';
import { startTutorialVideo } from './share-tutorial-video';

export type ShareTutorialOrigin = 'POST_LOGIN' | 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE';

const POSTER = '/share-tutorial/social-background/tutorial-social-background-poster.png';
const REEL = '/share-tutorial/social-background/tutorial-social-background.mp4';
const ICON = '/share-tutorial/icons';

const RECIPIENTS = [
  ['/share-tutorial/recipients/seongsu-garden-cafe.jpg', 'seongsu.zip', true],
  ['/share-tutorial/recipients/green-bread-workshop.jpg', 'bread.journal', false],
  ['/share-tutorial/recipients/eucalyptus-table.jpg', 'weekend.table', true],
  [POSTER, 'slow.seoul', false],
] as const;

const PLACES = [
  {
    address: '서울 성동구 연무장길 18',
    collection: '가보고 싶은 곳',
    image: '/share-tutorial/result-assets/seongsu-garden-cafe.jpg',
    memo: '햇살 좋은 오후에 들르기',
    name: '느린 오후 카페',
  },
  {
    address: '서울 성동구 성수이로 24',
    collection: '주말 브런치',
    image: '/share-tutorial/result-assets/green-bread-workshop.jpg',
    memo: '오전 식빵 나오는 시간 확인',
    name: '그린 브레드 작업실',
  },
  {
    address: '서울 성동구 서울숲길 11',
    collection: '저녁 약속',
    image: '/share-tutorial/result-assets/eucalyptus-table.jpg',
    memo: '창가 좌석을 미리 예약하기',
    name: '유칼 테이블',
  },
] as const;

function RasterIcon({
  name,
  size,
  white = false,
}: {
  readonly name: string;
  readonly size: number;
  readonly white?: boolean;
}) {
  return (
    <img
      alt=""
      aria-hidden
      className={`object-contain ${white ? 'brightness-0 invert' : ''}`}
      height={size}
      src={`${ICON}/${name}.png`}
      width={size}
    />
  );
}

function TutorialTopBar({
  dark = false,
  onExit,
}: {
  readonly dark?: boolean;
  readonly onExit: () => void;
}) {
  return (
    <div
      className={`absolute inset-x-0 top-0 z-30 flex min-h-[calc(56px+env(safe-area-inset-top))] items-end justify-end px-6 pt-[env(safe-area-inset-top)] pb-1 ${dark ? 'bg-black/40' : ''}`}
    >
      <button
        aria-label="공유 방법 연습 나가기"
        className={`flex min-h-11 min-w-11 items-center justify-center rounded-xl px-3 text-sm font-bold ${dark ? 'bg-black/30 text-white' : 'text-[#2c8a7b]'}`}
        onClick={onExit}
        type="button"
      >
        나가기
      </button>
    </div>
  );
}

function StaticBackdrop({ dim = false }: { readonly dim?: boolean }) {
  return (
    <div aria-hidden className="absolute inset-0 overflow-hidden bg-black">
      <img alt="" className="size-full object-cover" src={POSTER} />
      <div className={`absolute inset-0 ${dim ? 'bg-black/55' : 'bg-black/15'}`} />
      {!dim ? <div className="absolute inset-x-0 bottom-0 h-[48%] bg-[rgba(5,6,7,.88)]" /> : null}
    </div>
  );
}

function SocialBackdrop() {
  const [reduceMotion, setReduceMotion] = useState(
    () =>
      typeof window !== 'undefined' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches,
  );
  const [playbackUnavailable, setPlaybackUnavailable] = useState(false);
  const videoRef = useRef<HTMLVideoElement>(null);
  useEffect(() => {
    const media = window.matchMedia('(prefers-reduced-motion: reduce)');
    const update = () => setReduceMotion(media.matches);
    update();
    media.addEventListener?.('change', update);
    return () => media.removeEventListener?.('change', update);
  }, []);
  useEffect(() => {
    const video = videoRef.current;
    if (reduceMotion || playbackUnavailable || video === null) return;
    return startTutorialVideo(video, document, () => setPlaybackUnavailable(true));
  }, [playbackUnavailable, reduceMotion]);
  return (
    <div aria-hidden className="absolute inset-0 overflow-hidden bg-black">
      {reduceMotion || playbackUnavailable ? (
        <img alt="" className="size-full object-cover" src={POSTER} />
      ) : (
        <video
          autoPlay
          className="size-full object-cover"
          loop
          muted
          onError={() => setPlaybackUnavailable(true)}
          playsInline
          poster={POSTER}
          ref={videoRef}
          src={REEL}
        />
      )}
    </div>
  );
}

function Introduction({
  onExit,
  onStart,
}: {
  readonly onExit: () => void;
  readonly onStart: () => void;
}) {
  return (
    <div className="relative min-h-[100dvh] overflow-y-auto bg-black text-white">
      <StaticBackdrop />
      <TutorialTopBar dark onExit={onExit} />
      <div className="relative z-10 flex min-h-[100dvh] flex-col justify-end gap-[22px] px-6 pt-[250px] pb-[max(32px,env(safe-area-inset-bottom))]">
        <div className="grid gap-3">
          <div className="flex flex-wrap items-center gap-2.5">
            <img
              alt=""
              className="size-[42px] rounded-xl"
              src="/share-tutorial/dotolink-icon.png"
            />
            <span className="rounded-full border border-[rgba(107,219,201,.66)] bg-[rgba(56,168,150,.2)] px-4 py-2 text-xs font-semibold">
              DotoLink · 공유 튜토리얼
            </span>
          </div>
          <h1
            className="text-[34px] leading-10 font-bold tracking-[-.7px]"
            data-tutorial-stage-heading
            tabIndex={-1}
          >
            관심 있는 장소들을 DotoLink로 보내보세요
          </h1>
          <p className="text-[15px] leading-[22px] text-white/75">
            소셜 앱의 공유 버튼부터 DotoLink 선택까지, 실제 저장 없이 직접 연습해요.
          </p>
        </div>
        <div className="grid gap-2.5">
          <button
            aria-label="공유 방법 연습 시작"
            className="min-h-14 rounded-2xl bg-[#38a897] px-5 text-base font-bold text-white"
            onClick={onStart}
            type="button"
          >
            연습 시작하기
          </button>
          <p className="text-center text-xs leading-4 text-white/55">
            실제 앱으로 전송하거나 장소를 저장하지 않아요.
          </p>
        </div>
      </div>
    </div>
  );
}

function PassiveReelAction({ icon, label }: { readonly icon: string; readonly label: string }) {
  return (
    <div aria-hidden className="flex min-h-[70px] min-w-14 flex-col items-center gap-2">
      <span className="grid size-12 place-items-center rounded-full bg-black/30">
        <RasterIcon name={icon} size={26} white />
      </span>
      <span className="text-[11px] leading-[15px] font-semibold text-white">{label}</span>
    </div>
  );
}

function ReelBottomNavigation() {
  const items = [
    ['home', '홈'],
    ['search', '검색'],
    ['add', '만들기'],
    ['reels', '릴스'],
  ] as const;
  return (
    <div
      aria-hidden
      className="absolute inset-x-0 bottom-0 z-10 flex min-h-[54px] items-center justify-around border-t border-white/15 bg-black"
    >
      {items.map(([icon, label]) => (
        <span className="grid place-items-center gap-0.5 text-[9px] text-white" key={icon}>
          <RasterIcon name={icon} size={23} white />
          {label}
        </span>
      ))}
      <img
        alt=""
        className="size-6 rounded-full"
        src="/share-tutorial/app-icons/figma-instagram.png"
      />
    </div>
  );
}

function SocialContent({
  onExit,
  onShare,
}: {
  readonly onExit: () => void;
  readonly onShare: () => void;
}) {
  return (
    <div className="relative min-h-[100dvh] overflow-hidden bg-black text-white">
      <SocialBackdrop />
      <TutorialTopBar dark onExit={onExit} />
      <div className="absolute inset-x-0 bottom-[54px] z-10 flex items-end justify-between gap-2 px-4 pb-6">
        <div className="min-w-0 flex-1 pb-1">
          <p className="text-sm leading-5 font-bold">@dotolink_practice</p>
          <h2 className="mt-1 text-[17px] leading-[22px] font-bold">성수 맛집 3곳</h2>
          <p className="mt-1 text-xs leading-4">다음 주말에 다시 찾고 싶은 장소</p>
          <p className="mt-1 text-[11px] leading-[15px] text-white/55">
            #느린오후 #그린브레드 #유칼 · 연습용 콘텐츠
          </p>
        </div>
        <div className="flex shrink-0 flex-col items-end gap-4">
          <PassiveReelAction icon="heart" label="2.4천" />
          <PassiveReelAction icon="comment" label="128" />
          <div className="flex items-center gap-2">
            <div
              className="max-w-[190px] rounded-xl border border-[#b1fff1] bg-[#38a897] px-4 py-3 text-left text-[#171719]"
              data-tutorial-stage-heading
              tabIndex={-1}
            >
              <b className="block text-sm">여기를 눌러요</b>
              <span className="mt-1 block text-xs leading-4">
                마음에 든 콘텐츠의 공유 버튼이에요.
              </span>
            </div>
            <div className="flex min-h-[70px] min-w-14 flex-col items-center gap-2">
              <button
                aria-label="연습 릴스 공유하기"
                className="relative grid size-[68px] place-items-center rounded-full border-[3px] border-white/75 before:absolute before:inset-[7px] before:rounded-full before:border-2 before:border-white before:content-[''] motion-safe:animate-pulse"
                onClick={onShare}
                type="button"
              >
                <span className="relative z-10 grid size-[52px] place-items-center rounded-full border-[5px] border-white/55 bg-white">
                  <RasterIcon name="paperPlane" size={27} />
                </span>
              </button>
              <span className="text-[11px] leading-[15px] font-semibold">공유</span>
            </div>
          </div>
          <PassiveReelAction icon="more" label="더보기" />
        </div>
      </div>
      <ReelBottomNavigation />
    </div>
  );
}

function InactiveReel({ dim }: { readonly dim: 'source' | 'chooser' }) {
  return (
    <div aria-hidden className="absolute inset-0 overflow-hidden bg-black">
      <img alt="" className="size-full object-cover" src={POSTER} />
      <div className="absolute inset-x-4 right-[82px] bottom-20 text-center text-white">
        <h2 className="text-[30px] leading-[38px] font-bold">
          성수 맛집
          <br />
          3곳
        </h2>
        <p className="mt-2 text-xs">DotoLink가 만든 연습용 콘텐츠</p>
      </div>
      <div className={`absolute inset-0 ${dim === 'source' ? 'bg-black/55' : 'bg-black/50'}`} />
      <ReelBottomNavigation />
    </div>
  );
}

function OverlayFrame({
  children,
  dim,
  onExit,
  rounded = false,
}: {
  readonly children: ReactNode;
  readonly dim: 'source' | 'chooser';
  readonly onExit: () => void;
  readonly rounded?: boolean;
}) {
  return (
    <div className="relative min-h-[100dvh] overflow-hidden bg-black text-white">
      <InactiveReel dim={dim} />
      <TutorialTopBar dark onExit={onExit} />
      <div className="absolute inset-x-0 top-[calc(56px+env(safe-area-inset-top))] bottom-0 z-20 flex items-end">
        <div
          className={`max-h-full w-full overflow-y-auto border border-white/15 bg-[rgba(26,26,28,.99)] shadow-2xl ${rounded ? 'mx-2 mb-2 rounded-[28px]' : 'rounded-t-[30px]'}`}
        >
          {children}
        </div>
      </div>
    </div>
  );
}

function SourceAction({
  icon,
  label,
  appIcon,
}: {
  readonly icon?: string;
  readonly label: string;
  readonly appIcon?: string;
}) {
  return (
    <div
      aria-hidden
      className="flex min-h-[88px] w-[66px] flex-col items-center gap-[7px] text-center"
    >
      <span
        className={`grid size-[54px] place-items-center overflow-hidden rounded-full ${appIcon ? '' : 'bg-[#23272c]'}`}
      >
        {appIcon ? (
          <img alt="" className="size-[54px] rounded-full" src={appIcon} />
        ) : (
          <RasterIcon name={icon ?? 'share'} size={25} white />
        )}
      </span>
      <span className="text-[10px] leading-[13px] text-white/70">{label}</span>
    </div>
  );
}

function SourceShareSurface({
  onExit,
  onNext,
}: {
  readonly onExit: () => void;
  readonly onNext: () => void;
}) {
  return (
    <OverlayFrame dim="source" onExit={onExit}>
      <div className="grid gap-3 px-4 pt-2 pb-[max(24px,env(safe-area-inset-bottom))]">
        <div className="mx-auto h-[5px] w-11 rounded-full bg-[#d1d1d6]" />
        <h2 className="text-center text-[17px] leading-[22px] font-bold">공유</h2>
        <div className="flex min-h-[42px] items-center gap-2 rounded-xl bg-[rgba(118,118,128,.2)] px-[13px]">
          <RasterIcon name="search" size={18} white />
          <span className="min-w-0 flex-1 text-[15px] leading-[19px] text-white/45">
            사람 또는 그룹 검색
          </span>
          <span className="rounded-full border border-[#b1fff1]/40 bg-[#54c7b4]/15 px-2 py-1 text-[9px] leading-3 font-bold text-[#bdf1e8]">
            DotoLink 연습
          </span>
        </div>
        <div className="flex items-center justify-between">
          <b className="text-[13px] leading-[17px]">추천</b>
          <span className="text-[11px] leading-[14px] text-white/40">최근 공유</span>
        </div>
        <div className="flex gap-[17px] overflow-x-auto px-0.5 pb-0.5">
          {RECIPIENTS.map(([src, label, online]) => (
            <div aria-hidden className="w-[66px] shrink-0 text-center" key={label}>
              <span className="relative mx-auto block size-[58px]">
                <img
                  alt=""
                  className="size-[58px] rounded-full border border-white/30 object-cover"
                  src={src}
                />
                {online ? (
                  <span className="absolute right-px bottom-px size-3 rounded-full border-2 border-[#1a1a1c] bg-[#36c98f]" />
                ) : null}
              </span>
              <span className="mt-1.5 block truncate text-[10px] leading-[13px] font-semibold text-white/80">
                {label}
              </span>
            </div>
          ))}
        </div>
        <div className="h-px bg-white/10" />
        <b className="text-[13px] leading-[17px]">공유 옵션</b>
        <div className="flex items-start justify-between pt-1">
          <SourceAction
            appIcon="/share-tutorial/app-icons/figma-instagram.png"
            label="스토리에 추가"
          />
          <button
            aria-label="다른 앱으로 공유 연습하기"
            className="flex min-h-24 w-[70px] flex-col items-center gap-1 rounded-[18px] pt-px"
            data-tutorial-stage-heading
            onClick={onNext}
            type="button"
          >
            <span className="relative grid size-[62px] place-items-center rounded-full bg-[#54c7b4]/15 shadow-[0_0_12px_#54c7b4] ring-2 ring-[#b1fff1] motion-safe:animate-pulse">
              <span className="grid size-[54px] place-items-center rounded-full border border-white/90 bg-[#ecfbf7]">
                <RasterIcon name="share" size={25} />
              </span>
            </span>
            <span className="text-[10px] leading-[13px] font-bold text-[#bdf1e8]">
              공유 대상...
            </span>
          </button>
          <SourceAction icon="link" label="링크 복사" />
          <SourceAction appIcon="/share-tutorial/app-icons/figma-messages.png" label="메시지" />
          <SourceAction icon="download" label="다운로드" />
        </div>
      </div>
    </OverlayFrame>
  );
}

function ChooserApp({ src, label }: { readonly src: string; readonly label: string }) {
  return (
    <div aria-hidden className="flex min-h-[104px] w-[74px] flex-col items-center gap-[5px] pt-px">
      <img alt="" className="size-[60px] rounded-2xl" src={src} />
      <span className="text-[11px] leading-[15px] font-semibold">{label}</span>
    </div>
  );
}

function SimulatedChooser({
  onExit,
  onNext,
}: {
  readonly onExit: () => void;
  readonly onNext: () => void;
}) {
  return (
    <OverlayFrame dim="chooser" onExit={onExit} rounded>
      <div className="px-[18px] pt-2 pb-[max(16px,env(safe-area-inset-bottom))]">
        <div className="mx-auto h-[5px] w-11 rounded-full bg-[#d1d1d6]" />
        <div className="flex min-h-[70px] items-center gap-[11px]">
          <div className="relative grid size-[54px] shrink-0 place-items-center overflow-hidden rounded-[10px] bg-[#2c8a7b] text-lg font-bold">
            <span className="absolute top-3 -right-2 size-[38px] rounded-full bg-[#38a897]/80" />
            <span className="relative">▶</span>
          </div>
          <div className="min-w-0 flex-1">
            <b className="block truncate text-[13px] leading-[17px]">성수의 느린 오후</b>
            <span className="block truncate text-[11px] leading-[14px] text-white/55">
              instagram.com · 연습용 콘텐츠
            </span>
          </div>
          <span className="rounded-full border border-white/15 bg-white/10 px-[9px] py-[5px] text-[10px] leading-[13px] font-semibold text-white/70">
            연습 화면
          </span>
          <span className="text-white/55">⌄</span>
        </div>
        <div className="mb-3 h-px bg-white/15" />
        <div className="flex justify-between">
          <ChooserApp label="AirDrop" src="/share-tutorial/app-icons/figma-airdrop.png" />
          <button
            aria-label="연습 공유 대상 DotoLink 선택"
            className="flex min-h-[104px] w-[74px] flex-col items-center gap-[5px] rounded-[22px] pt-px"
            data-tutorial-stage-heading
            onClick={onNext}
            type="button"
          >
            <span className="relative grid size-[68px] place-items-center rounded-[21px] bg-[#54c7b4]/15 shadow-[0_0_13px_#54c7b4] ring-2 ring-[#b1fff1] motion-safe:animate-pulse">
              <img
                alt=""
                className="size-[60px] rounded-2xl"
                src="/share-tutorial/dotolink-icon.png"
              />
            </span>
            <span className="text-[11px] leading-[15px] font-semibold">DotoLink</span>
          </button>
          <ChooserApp label="메모" src="/share-tutorial/app-icons/figma-notes.png" />
          <ChooserApp label="메시지" src="/share-tutorial/app-icons/figma-messages.png" />
        </div>
        <div className="mb-4 h-px bg-white/15" />
        <div className="flex justify-around">
          {(
            [
              ['copy', '복사'],
              ['readingList', '읽기 목록에 추가'],
              ['markup', '마크업'],
            ] as const
          ).map(([icon, label]) => (
            <div
              aria-hidden
              className="flex w-[92px] flex-col items-center gap-2 text-center"
              key={icon}
            >
              <span className="grid size-[52px] place-items-center rounded-full bg-white/10">
                <RasterIcon name={icon} size={28} white />
              </span>
              <span className="text-[11px] leading-[15px] text-white/85">{label}</span>
            </div>
          ))}
        </div>
      </div>
    </OverlayFrame>
  );
}

function DetailRow({
  glyph,
  label,
  value,
}: {
  readonly glyph: string;
  readonly label: string;
  readonly value: string;
}) {
  return (
    <div className="flex min-h-[52px] items-center gap-3 py-1">
      <span
        aria-hidden
        className="grid size-9 shrink-0 place-items-center rounded-[11px] bg-[#e8f8f4] text-base font-extrabold text-[#2a9c8b]"
      >
        {glyph}
      </span>
      <span className="min-w-0 flex-1">
        <span className="block text-[11px] leading-[15px] text-[#8b8c90]">{label}</span>
        <span className="block text-sm leading-5 font-bold text-[#2a2b2e]">{value}</span>
      </span>
    </div>
  );
}

function SavedLinkPreview({ index }: { readonly index: number }) {
  const place = PLACES[index]!;
  return (
    <article
      aria-label={`3개 중 ${index + 1}번째 장소. Instagram 연습용 콘텐츠, 성수의 느린 오후. 장소 ${place.name}, ${place.address}. 메모 ${place.memo}. 컬렉션 ${place.collection}.`}
      className="w-full overflow-hidden rounded-3xl bg-white shadow-[0_8px_18px_rgba(0,0,0,.1)]"
      role="listitem"
    >
      <div className="relative h-[214px] bg-[#141415]">
        <img alt="" className="size-full object-cover" src={place.image} />
        <div className="absolute inset-0 bg-black/15" />
        <span className="absolute top-3.5 right-3.5 rounded-full bg-[rgba(15,15,18,.72)] px-2.5 py-1.5 text-[11px] leading-[14px] font-bold text-white">
          {index + 1} / 3
        </span>
        <span className="absolute bottom-3.5 left-4 flex min-h-8 items-center gap-[7px] rounded-full bg-[rgba(15,15,18,.74)] px-2.5 py-1.5 text-[11px] leading-[15px] font-bold text-white">
          <span className="grid size-5 place-items-center rounded-[7px] bg-[#d13077]">◎</span>
          Instagram · 연습용
        </span>
      </div>
      <div className="px-5 pt-[18px] pb-[18px]">
        <h2 className="text-[22px] leading-[29px] font-bold tracking-[-.35px]">성수의 느린 오후</h2>
        <p className="mt-0.5 text-xs leading-[17px] text-[#76777c]">
          instagram.com · 연습용 콘텐츠
        </p>
        <div className="mt-3.5 mb-1.5 h-px bg-[#ececea]" />
        <DetailRow glyph="⌖" label="장소" value={place.name} />
        <DetailRow glyph="✎" label="메모" value={place.memo} />
        <DetailRow glyph="♡" label="컬렉션" value={place.collection} />
      </div>
    </article>
  );
}

function ResultPreview({
  onComplete,
  onExit,
}: {
  readonly onComplete: () => void;
  readonly onExit: () => void;
}) {
  return (
    <div className="relative flex h-[100dvh] flex-col overflow-hidden bg-[#f5f4f0] pt-[calc(56px+env(safe-area-inset-top))] text-[#171719]">
      <TutorialTopBar onExit={onExit} />
      <div
        className="mx-6 mt-2 rounded-[18px] border border-[#b8e4da] bg-[#e3f4f0] px-6 py-[11px]"
        data-tutorial-stage-heading
        tabIndex={-1}
      >
        <b className="block text-sm text-[#197a6b]">마지막 단계</b>
        <span className="mt-1 block text-xs text-[#41736b]">
          세 장소를 확인한 뒤 연습을 마쳐요.
        </span>
      </div>
      <div className="min-h-0 flex-1 [scrollbar-width:none] overflow-y-auto pt-4 pb-[calc(104px+env(safe-area-inset-bottom))] [&::-webkit-scrollbar]:hidden">
        <div className="flex flex-wrap items-center justify-between gap-2 px-6">
          <span className="flex items-center gap-2 text-sm leading-5 font-bold">
            <img alt="" className="size-7 rounded-lg" src="/share-tutorial/dotolink-icon.png" />
            Saved Link Preview
          </span>
          <span className="text-[11px] leading-4 text-[#76777c]">위아래로 스크롤해 장소 보기</span>
        </div>
        <div
          aria-label="찾은 장소 3개. 위아래로 스크롤해 확인합니다."
          className="mt-3 grid gap-3 px-6 pb-4"
          role="list"
        >
          {PLACES.map((place, index) => (
            <SavedLinkPreview index={index} key={place.name} />
          ))}
        </div>
      </div>
      <div className="fixed inset-x-0 bottom-0 z-20 mx-auto grid w-full max-w-[480px] gap-2 bg-[#f5f4f0] px-6 pt-2 pb-[max(24px,env(safe-area-inset-bottom))]">
        <button
          aria-label="공유 연습 완료하기"
          className="min-h-14 rounded-2xl bg-[#38a897] text-base font-bold text-white"
          onClick={onComplete}
          type="button"
        >
          연습 완료하기
        </button>
        <p className="text-center text-xs leading-4 text-[#76777c]">
          연습 화면이라 실제 게시물이나 장소는 저장되지 않아요.
        </p>
      </div>
    </div>
  );
}

const CONFETTI = ['#f9ce34', '#ee2a7b', '#8a3ab9', '#4de1c1', '#f78b45', '#5b8cff'];

function Completion({
  onExit,
  onRepeat,
}: {
  readonly onExit: () => void;
  readonly onRepeat: () => void;
}) {
  return (
    <div className="relative flex min-h-[100dvh] items-center overflow-y-auto bg-[#070909] px-6 py-[max(24px,env(safe-area-inset-top))] text-white">
      <div aria-hidden className="pointer-events-none absolute inset-0 overflow-hidden">
        {Array.from({ length: 30 }, (_, index) => (
          <span
            className="absolute h-3 w-1 rounded-sm motion-safe:animate-pulse"
            key={index}
            style={{
              backgroundColor: CONFETTI[index % CONFETTI.length]!,
              left: `${6 + ((index * 31) % 88)}%`,
              top: `${3 + ((index * 47) % 78)}%`,
              transform: `rotate(${index * 37}deg)`,
            }}
          />
        ))}
      </div>
      <div className="relative z-10 mx-auto grid w-full max-w-[520px] justify-items-center gap-3.5">
        <div
          className="grid justify-items-center gap-2.5"
          data-tutorial-stage-heading
          tabIndex={-1}
        >
          <h1 className="text-center text-[34px] leading-[41px] font-bold tracking-[-.7px]">
            모든 장소를,
            <br />한 곳에!
          </h1>
          <p className="rounded-full border border-[#59c7b2]/40 bg-[#38a897]/15 px-3.5 py-[7px] text-[13px] leading-[18px] font-bold text-[#bdf1e8]">
            ✓ 공유 연습을 성공적으로 마쳤어요!
          </p>
        </div>
        <div
          aria-label="완성된 DotoLink 미리보기 화면"
          className="relative h-[416px] w-[230px] rounded-[34px] border-[3px] border-[#54c7b4] bg-[#121315] p-[7px] shadow-[0_18px_24px_rgba(0,0,0,.5)]"
        >
          <span className="absolute top-1 left-1/2 z-30 h-3.5 w-16 -translate-x-1/2 rounded-full bg-[#080809]" />
          <div className="h-full overflow-hidden rounded-[25px] bg-[#f5f4f0] text-[#171719]">
            <div className="flex h-[43px] items-center justify-center gap-[5px] pt-3.5">
              <img alt="" className="size-[15px] rounded" src="/share-tutorial/dotolink-icon.png" />
              <b className="text-[8px]">DotoLink 미리보기</b>
            </div>
            <div className="mx-2.5 rounded-[10px] border border-[#b8e4da] bg-[#e3f4f0] px-2.5 py-1.5">
              <b className="block text-[7px] leading-[9px] text-[#197a6b]">마지막 단계</b>
              <span className="block text-[6px] leading-2 text-[#41736b]">
                세 장소를 확인한 뒤 연습을 마쳐요.
              </span>
            </div>
            <div className="mx-2.5 mt-2 overflow-hidden rounded-[13px] bg-white">
              <div className="relative h-[116px]">
                <img alt="" className="size-full object-cover" src={POSTER} />
                <span className="absolute bottom-[7px] left-[7px] flex items-center gap-[3px] rounded-full bg-black/70 px-[5px] py-[3px] text-[6px] font-bold text-white">
                  <img
                    alt=""
                    className="size-2.5 rounded"
                    src="/share-tutorial/app-icons/figma-instagram.png"
                  />
                  Instagram
                </span>
              </div>
              <div className="px-2.5 py-[9px]">
                <b className="block text-xs leading-[15px]">성수의 느린 오후</b>
                <span className="mb-[5px] block text-[6px] leading-[9px] text-[#76777c]">
                  instagram.com · 연습용 콘텐츠
                </span>
                {[
                  ['장소', '느린 오후 카페 · 서울'],
                  ['메모', '주말 브런치 후보'],
                  ['컬렉션', '가보고 싶은 곳'],
                ].map(([label, value]) => (
                  <span className="block border-t border-[#ececea] py-1" key={label}>
                    <span className="block text-[6px] leading-2 text-[#8b8c90]">{label}</span>
                    <b className="block text-[7px] leading-[10px]">{value}</b>
                  </span>
                ))}
              </div>
            </div>
            <div className="mx-2.5 mt-2 grid h-[29px] place-items-center rounded-full bg-[#38a897] text-[7px] font-bold text-white">
              연습 완료하기
            </div>
          </div>
        </div>
        <div className="grid w-full gap-2">
          <button
            aria-label="공유 방법 연습 마치기"
            className="min-h-14 rounded-2xl bg-white text-base font-bold text-[#171719]"
            onClick={onExit}
            type="button"
          >
            계속
          </button>
          <button
            aria-label="공유 방법 다시 연습하기"
            className="min-h-11 rounded-full text-[13px] font-semibold text-white/70"
            onClick={onRepeat}
            type="button"
          >
            다시 연습하기
          </button>
        </div>
      </div>
    </div>
  );
}

export function ShareTutorialScreen({
  onExit,
  origin,
}: {
  readonly origin: ShareTutorialOrigin;
  readonly onExit: () => void;
}) {
  const [state, dispatch] = useReducer(reduceShareTutorial, INITIAL_SHARE_TUTORIAL_STATE);
  const dialogRef = useRef<HTMLElement>(null);
  const historyAuthorityRef = useRef<ReturnType<
    typeof createBrowserShareTutorialHistoryAuthority
  > | null>(null);
  const finishedRef = useRef(false);
  const historyAuthority = useCallback(() => {
    historyAuthorityRef.current ??= createBrowserShareTutorialHistoryAuthority();
    return historyAuthorityRef.current;
  }, []);
  const finish = useCallback(() => {
    if (finishedRef.current) return;
    finishedRef.current = true;
    onExit();
  }, [onExit]);
  const requestExit = useCallback(() => {
    historyAuthority().requestExit(finish);
  }, [finish, historyAuthority]);
  useEffect(() => historyAuthority().activate(finish), [finish, historyAuthority]);
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        requestExit();
        return;
      }
      if (event.key !== 'Tab') return;
      const focusable = Array.from(
        dialogRef.current?.querySelectorAll<HTMLElement>(
          'button:not(:disabled), a[href], input:not(:disabled), [tabindex]:not([tabindex="-1"])',
        ) ?? [],
      );
      if (focusable.length === 0) {
        event.preventDefault();
        return;
      }
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      if (
        event.shiftKey &&
        (document.activeElement === first || !dialogRef.current?.contains(document.activeElement))
      ) {
        event.preventDefault();
        last?.focus();
      } else if (
        !event.shiftKey &&
        (document.activeElement === last || !dialogRef.current?.contains(document.activeElement))
      ) {
        event.preventDefault();
        first?.focus();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [requestExit]);
  useEffect(() => {
    const frame = window.requestAnimationFrame(() =>
      document.querySelector<HTMLElement>('[data-tutorial-stage-heading]')?.focus(),
    );
    return () => window.cancelAnimationFrame(frame);
  }, [state.stage]);
  return (
    <section
      aria-label="DotoLink 공유 방법 연습"
      aria-modal="true"
      className="fixed inset-0 z-[100] mx-auto min-h-[100dvh] w-full max-w-[480px] overflow-hidden bg-black"
      data-origin={origin}
      id="main-content"
      ref={dialogRef}
      role="dialog"
    >
      {state.stage === 'INTRODUCTION' ? (
        <Introduction onExit={requestExit} onStart={() => dispatch({ type: 'START_PRACTICE' })} />
      ) : null}
      {state.stage === 'SOCIAL_CONTENT' ? (
        <SocialContent
          onExit={requestExit}
          onShare={() => dispatch({ type: 'PRESS_SOCIAL_SHARE' })}
        />
      ) : null}
      {state.stage === 'SOURCE_SHARE_SURFACE' ? (
        <SourceShareSurface
          onExit={requestExit}
          onNext={() => dispatch({ type: 'OPEN_SIMULATED_CHOOSER' })}
        />
      ) : null}
      {state.stage === 'SIMULATED_CHOOSER' ? (
        <SimulatedChooser
          onExit={requestExit}
          onNext={() => dispatch({ type: 'SELECT_PINPOP_TARGET' })}
        />
      ) : null}
      {state.stage === 'RESULT_PREVIEW' ? (
        <ResultPreview
          onComplete={() => dispatch({ type: 'PRESS_TUTORIAL_SHARE' })}
          onExit={requestExit}
        />
      ) : null}
      {state.stage === 'PRACTICE_COMPLETE' ? (
        <Completion onExit={requestExit} onRepeat={() => dispatch({ type: 'REPEAT_PRACTICE' })} />
      ) : null}
    </section>
  );
}
