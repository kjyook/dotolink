'use client';

import { useState } from 'react';
import { ProductSheet } from '../../components/layout/product-sheet';
import { MyInfoReadyContent, useAuth } from '../auth';
import { useShareTutorial } from '../share-tutorial';
import { useMyInfoActions } from './actions';

export function MyInfoScreen() {
  const auth = useAuth();
  const actions = useMyInfoActions();
  const { openTutorial } = useShareTutorial();
  const [confirmLogout, setConfirmLogout] = useState(false);
  return (
    <main
      id="main-content"
      className="mx-auto flex w-full max-w-[390px] flex-1 flex-col bg-[#f7f3ec] tracking-[-.25px] text-[#1e1b18]"
    >
      <div
        aria-hidden={confirmLogout || undefined}
        className="flex min-h-full flex-1 flex-col"
        inert={confirmLogout || undefined}
      >
        <MyInfoReadyContent
          onOpenAnnouncements={actions.onAnnouncements}
          onOpenSupport={actions.onSupport}
          onOpenAccount={auth.openAccountManagement}
          onOpenLogout={() => setConfirmLogout(true)}
          onOpenTutorial={() => openTutorial('MANUAL_MY_PAGE')}
        />
      </div>
      {confirmLogout ? (
        <ProductSheet label="로그아웃 확인" tone="canvas" onClose={() => setConfirmLogout(false)}>
          <div className="grid gap-2">
            <h2 className="text-[22px] leading-[30px] font-bold">로그아웃할까요?</h2>
            <p className="text-sm leading-[23px] text-[#6a635a]">
              이 기기에서 로그아웃돼요.
              <br />
              저장한 장소는 그대로 보관됩니다.
            </p>
          </div>
          <div className="mt-2 grid gap-2">
            <button
              className="min-h-[52px] rounded-2xl bg-[#38a897] text-[15px] leading-6 font-bold text-white"
              onClick={() => {
                setConfirmLogout(false);
                void auth.logout('current');
              }}
              type="button"
            >
              로그아웃
            </button>
            <button
              className="min-h-[52px] rounded-2xl text-[15px] leading-6 font-bold text-[#2c8a7b]"
              onClick={() => setConfirmLogout(false)}
              type="button"
            >
              취소
            </button>
          </div>
        </ProductSheet>
      ) : null}
    </main>
  );
}
