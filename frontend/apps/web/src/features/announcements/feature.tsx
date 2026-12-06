'use client';
import Link from 'next/link';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import {
  CommunicationEmpty,
  CommunicationError,
  communicationButton,
  communicationSecondary,
  communicationTime,
} from '../support';
import { AnnouncementController } from './model';

export const announcementEntryEnabled =
  process.env.NEXT_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED === 'true';
export const announcementCategoryLabel = {
  GENERAL: '공지',
  UPDATE: '업데이트',
  MAINTENANCE: '점검',
  INCIDENT: '장애 안내',
} as const;
const MARKER = '__pinpopAnnouncementDetail';
export function AnnouncementsScreen() {
  const [model] = useState(() => new AnnouncementController());
  const state = useSyncExternalStore(model.subscribe, model.snapshot, model.snapshot);
  const marker = useRef(false);
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (!announcementEntryEnabled) return;
    const synchronize = () => model.setVisible(document.visibilityState === 'visible');
    const focus = () => {
      synchronize();
      void model.refresh();
    };
    synchronize();
    window.addEventListener('focus', focus);
    document.addEventListener('visibilitychange', synchronize);
    return () => {
      model.setVisible(false);
      window.removeEventListener('focus', focus);
      document.removeEventListener('visibilitychange', synchronize);
    };
  }, [model]);
  useEffect(() => {
    if (state.selected !== null) {
      if (window.history.state?.[MARKER] !== true)
        window.history.pushState(
          { ...(window.history.state ?? {}), [MARKER]: true },
          '',
          window.location.href,
        );
      marker.current = true;
      heading.current?.focus();
    } else if (marker.current && window.history.state?.[MARKER] === true) {
      marker.current = false;
      window.history.back();
    }
    const back = () => {
      if (!marker.current) return;
      marker.current = false;
      model.list();
    };
    window.addEventListener('popstate', back);
    return () => window.removeEventListener('popstate', back);
  }, [model, state.selected]);
  return (
    <main
      id="main-content"
      className="mx-auto grid w-full max-w-[390px] content-start gap-5 px-5 pt-3 pb-10 text-[#1e1b18]"
    >
      <header className="flex flex-wrap items-center gap-2">
        {state.selected !== null ? (
          <button
            className={communicationButton}
            onClick={() => model.list()}
            type="button"
            aria-label="공지 목록으로"
          >
            ←
          </button>
        ) : (
          <Link
            prefetch={false}
            className={communicationButton}
            href="/me"
            aria-label="마이페이지로"
          >
            ←
          </Link>
        )}
        <h1 className="min-w-0 flex-1 text-xl leading-8 font-bold" ref={heading} tabIndex={-1}>
          공지사항
        </h1>
        <button
          className={communicationButton + ' ml-auto max-w-full'}
          onClick={() => {
            void model.refresh();
          }}
          type="button"
          disabled={!announcementEntryEnabled}
        >
          새로고침
        </button>
      </header>
      {!announcementEntryEnabled ? (
        <CommunicationEmpty>공지사항을 준비하고 있어요.</CommunicationEmpty>
      ) : (
        <>
          {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}
          {state.loading ? <p role="status">소식을 불러오는 중이에요.</p> : null}
          {state.selected === null ? (
            <>
              <div className="grid gap-2">
                <h2 className="text-xl leading-8 font-bold">도토링크의 소식</h2>
                <p className="text-sm leading-7 text-[#6a635a]">
                  업데이트와 중요한 안내를 모았어요.
                </p>
              </div>
              {!state.loading && !state.error && state.items.length === 0 ? (
                <CommunicationEmpty>
                  아직 등록된 공지가 없어요. 새 소식이 생기면 여기에서 알려드릴게요.
                </CommunicationEmpty>
              ) : null}
              <ul className="grid gap-3">
                {state.items.map((notice) => (
                  <li key={notice.id}>
                    <button
                      className="grid min-h-11 w-full gap-3 rounded-2xl bg-white p-5 text-left outline-offset-4 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                      onClick={() => model.select(notice.id)}
                      type="button"
                    >
                      <span className="flex flex-wrap gap-2 text-xs leading-6 text-[#6a635a]">
                        <span>{announcementCategoryLabel[notice.category]}</span>
                        {notice.pinned ? (
                          <span className="font-semibold text-[#2c8a7b]">상단 고정</span>
                        ) : null}
                        <span>{communicationTime(notice.publishedAt)}</span>
                      </span>
                      <strong className="text-base leading-7 break-words">{notice.title}</strong>
                    </button>
                  </li>
                ))}
              </ul>
              {state.cursor ? (
                <button
                  className={communicationSecondary}
                  disabled={state.loading}
                  onClick={() => model.next()}
                  type="button"
                >
                  공지 더 보기
                </button>
              ) : null}
            </>
          ) : state.detail ? (
            <article className="grid gap-5 rounded-2xl bg-white p-5">
              <p className="text-xs leading-6 text-[#6a635a]">
                {announcementCategoryLabel[state.detail.category]}
              </p>
              <h2 className="text-xl leading-9 font-bold break-words">{state.detail.title}</h2>
              <p className="text-xs leading-6 text-[#6a635a]">
                게시 {communicationTime(state.detail.publishedAt)}
                <br />
                수정 {communicationTime(state.detail.updatedAt)}
              </p>
              <p className="text-base leading-8 break-words whitespace-pre-wrap">
                {state.detail.body}
              </p>
              <button className={communicationSecondary} onClick={() => model.list()} type="button">
                목록으로
              </button>
            </article>
          ) : null}
          {state.error ? (
            <button
              className={communicationSecondary}
              onClick={() => {
                void model.refresh();
              }}
              type="button"
            >
              다시 시도
            </button>
          ) : null}
        </>
      )}
    </main>
  );
}
