import { useEffect, useRef, useState } from 'react';
import { BackHandler, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { usePageBack, type PageNavigation } from '../../../components/layout/page-navigation';
import { useCommunitySnapshot } from '../model/use-snapshot';
import type { CommunityPageId, CommunitySession } from '../model/session';
import { CommunityBlocksPage } from './blocks-page';
import { CommunityComposePage } from './compose-page';
import { CommunityHomePage } from './home-page';
import { AppBar, PageTopInset, StateCard } from './parts';
import { CommunityPostPage } from './post-page';
import { B } from './theme';

type Props = { session: CommunitySession; page: CommunityPageId; epoch: number; navigation?: PageNavigation; bottomInset?: number };

/**
 * One board page. The home sits in the community tab above the tab bar; detail and composer pages sit on the root page
 * stack. While the board has a "준비 중" signal (R9) every open page shows "준비 중".
 */
export function CommunityPage({ session, page, epoch, navigation, bottomInset = 0 }: Props) {
  const snapshot = useCommunitySnapshot(session);
  const insets = useSafeAreaInsets();
  const frame = useRef<View>(null);
  const [topInset, setTopInset] = useState<number | null>(null);
  const top = snapshot.pages.at(-1) === page;
  const unavailable = snapshot.unavailable;
  const onBack = unavailable ? () => session.leave() : () => session.back();
  // The composer owns its guarded back policy; every other page pops directly.
  const composer = page === 'compose' && !unavailable;
  const back = usePageBack(composer ? undefined : navigation, { onBack });
  useEffect(() => {
    if (composer || navigation || !top) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => { onBack(); return true; });
    return () => subscription.remove();
  }, [composer, navigation, top, onBack]);
  return (
    <View ref={frame} style={{ flex: 1, backgroundColor: page === 'home' ? B.cream : B.card }}
      onLayout={() => frame.current?.measureInWindow((_x, y) => setTopInset(Math.max(0, Math.round(insets.top - y))))}
      accessibilityElementsHidden={!top} importantForAccessibility={top ? 'auto' : 'no-hide-descendants'}>
      <PageTopInset.Provider value={topInset}>
      {page === 'home' ? (
        <CommunityHomePage session={session} snapshot={snapshot} epoch={epoch} onBack={back} bottomInset={bottomInset} />
      ) : unavailable ? (
        <View style={{ flex: 1 }}>
          <AppBar title="동네 게시판" onBack={back} />
          <View style={{ paddingTop: 24 }}>
            <StateCard testID="community-unavailable" icon="clock" title="동네 게시판을 준비 중이에요"
              body="조금만 기다려 주세요. 준비가 끝나면 마을회관에서 바로 들어올 수 있어요." action="마을로 돌아가기" onAction={() => session.leave()} />
          </View>
        </View>
      ) : page === 'blocks' ? (
        <CommunityBlocksPage session={session} snapshot={snapshot} epoch={epoch} onBack={back} />
      ) : page === 'compose' ? (
        <CommunityComposePage session={session} snapshot={snapshot} epoch={epoch} navigation={navigation} />
      ) : (
        <CommunityPostPage session={session} snapshot={snapshot} postId={page.slice('post:'.length)} epoch={epoch} onBack={back} />
      )}
      </PageTopInset.Provider>
    </View>
  );
}
