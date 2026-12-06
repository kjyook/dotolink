import { useCallback, useSyncExternalStore } from 'react';
import type { PageNavigation } from '../../components/layout/page-navigation';
import type { PlaygroundPageId, PlaygroundSession } from './model/session';
import { AcornTenPage } from './ui/acorn-ten/ten-page';
import { CelebrationScreen } from './ui/celebration';
import { PlaygroundHub } from './ui/hub';
import { CandyButton, PlaygroundHeader, PlaygroundNotice } from './ui/kit';
import { OddEvenPage } from './ui/odd-even';
import { PlaygroundPageFrame } from './ui/page-frame';
import { RankingsPage } from './ui/rankings';
import { PlaygroundRulesSheet } from './ui/rules-sheet';
import { ScratchPage } from './ui/scratch';

export interface PlaygroundPageProps {
  readonly session: PlaygroundSession;
  readonly page: PlaygroundPageId;
  readonly epoch: number;
  readonly navigation?: PageNavigation;
}

/** Page registry: one playground page by id, with the shared loading / unavailable states. */
export function PlaygroundPage({ session, page, epoch, navigation }: PlaygroundPageProps) {
  const snapshot = useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
  const top = snapshot.pages.at(-1) === page;
  const onBack = useCallback(() => {
    if (page === 'celebration') void session.acknowledgeCelebration();
    else session.back();
  }, [page, session]);
  const data = snapshot.data;
  let body;
  if (snapshot.phase === 'unavailable')
    body = (
      <>
        <PlaygroundHeader title="" onBack={() => session.leave()} />
        <PlaygroundNotice
          testID="playground-unavailable"
          title="놀이터 준비 중"
          body="놀이터를 준비하고 있어요. 조금 뒤에 다시 놀러 와요."
          actions={<CandyButton label="마을로 돌아가기" tone="cream" onPress={() => session.leave()} testID="playground-unavailable-village" />}
        />
      </>
    );
  else if (!data)
    body = (
      <>
        <PlaygroundHeader title="" onBack={onBack} />
        <PlaygroundNotice
          testID={snapshot.phase === 'error' ? 'playground-error' : 'playground-loading'}
          title={snapshot.phase === 'error' ? '잠시 문제가 있어요' : '불러오는 중'}
          body={snapshot.phase === 'error' ? '연결을 확인하고 다시 시도해 주세요.' : undefined}
          actions={
            snapshot.phase === 'error' ? (
              <CandyButton label="다시 시도" tone="green" onPress={() => void session.refresh(true)} testID="playground-retry" />
            ) : null
          }
        />
      </>
    );
  else if (page === 'hub') body = <PlaygroundHub session={session} state={data} />;
  else if (page === 'scratch') body = <ScratchPage session={session} state={data} />;
  else if (page === 'ten') body = <AcornTenPage session={session} state={data} />;
  else if (page === 'odd-even') body = <OddEvenPage session={session} state={data} />;
  else if (page === 'rankings') body = <RankingsPage session={session} state={data} epoch={epoch} tab={snapshot.rankingTab} />;
  else
    body = snapshot.celebration ? (
      <CelebrationScreen
        celebration={snapshot.celebration}
        onDone={() => void session.acknowledgeCelebration()}
        onLeague={() => {
          void session.acknowledgeCelebration();
          session.open('rankings', 'LEAGUE');
        }}
      />
    ) : null;
  return (
    <PlaygroundPageFrame
      navigation={navigation}
      onBack={onBack}
      top={top}
      dim={page === 'celebration' ? 0.45 : undefined}
      testID={`playground-page-${page}`}
    >
      {body}
      {top && page === 'hub' ? (
        <PlaygroundRulesSheet visible={snapshot.rulesOpen} state={data} onClose={() => session.setRulesOpen(false)} />
      ) : null}
    </PlaygroundPageFrame>
  );
}
