import { createContext, useContext, useEffect, useRef, type ReactNode, type RefObject } from 'react';
import { BackHandler, Pressable, StyleSheet, View } from 'react-native';
import BottomSheet, { BottomSheetBackdrop, BottomSheetFooter, type BottomSheetBackdropProps, type BottomSheetFooterProps } from '@gorhom/bottom-sheet';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { RoundIcon, tone } from './schedule-ui';
import { translateText } from '../../components/ui/localization';

const ScheduleFooterContent = createContext<ReactNode>(null);
const DEFAULT_SNAP_POINTS = ['55%', '94%'];

function ScheduleSheetFooter(props: BottomSheetFooterProps) {
  const footer = useContext(ScheduleFooterContent), insets = useSafeAreaInsets();
  return <BottomSheetFooter {...props}>
    <View style={[styles.footer, { paddingBottom: Math.max(16, insets.bottom) }]}>{footer}</View>
  </BottomSheetFooter>;
}

function ScheduleSheetBackdrop(props: BottomSheetBackdropProps) {
  return <BottomSheetBackdrop {...props} appearsOnIndex={0} disappearsOnIndex={-1} pressBehavior="close" />;
}

/** `title`은 UI 문구로 보고 번역한다. 장소 이름이 든 제목은 `contentTitle`을 주면 그대로 둔다. */
export function ScheduleSheet({ title, contentTitle = false, children, footer, onClose, detent = 1, onDetentChange, sheetRef, snapPoints = DEFAULT_SNAP_POINTS }: {
  title: string; contentTitle?: boolean; children: ReactNode; footer: ReactNode; onClose: () => void;
  detent?: number; onDetentChange?: (index: number) => void; sheetRef?: RefObject<BottomSheet | null>;
  snapPoints?: string[];
}) {
  const localRef = useRef<BottomSheet>(null), insets = useSafeAreaInsets();
  const closeRef = useRef(onClose); closeRef.current = onClose;
  useEffect(() => {
    const sub = BackHandler.addEventListener('hardwareBackPress', () => { closeRef.current(); return true; });
    return () => sub.remove();
  }, []);
  return <GestureHandlerRootView style={StyleSheet.absoluteFill} pointerEvents="box-none">
    <ScheduleFooterContent value={footer}>
      <BottomSheet ref={sheetRef ?? localRef} index={detent} snapPoints={snapPoints} enableDynamicSizing={false}
        enablePanDownToClose keyboardBehavior="interactive" keyboardBlurBehavior="restore" android_keyboardInputMode="adjustResize"
        topInset={insets.top} backgroundStyle={styles.background} handleIndicatorStyle={styles.handle}
        footerComponent={ScheduleSheetFooter}
        backdropComponent={ScheduleSheetBackdrop}
        onChange={index => { if (index < 0) closeRef.current(); else onDetentChange?.(index); }}>
        <View style={styles.content} accessibilityViewIsModal>
          <View style={styles.header}><Text accessibilityRole="header" style={styles.title} translate={!contentTitle}>{title}</Text>
            <Pressable accessibilityRole="button" accessibilityLabel={contentTitle ? title + ' ' + translateText('닫기') : translateText(title + ' 닫기')} onPress={onClose} style={styles.close}><RoundIcon name="close" size={36} iconSize={18} background={tone.page} color={tone.ink} /></Pressable>
          </View>
          {children}
        </View>
      </BottomSheet>
    </ScheduleFooterContent>
  </GestureHandlerRootView>;
}
const styles = StyleSheet.create({
  content: { flex: 1 }, background: { backgroundColor: c.surface, borderRadius: 28 }, handle: { width: 36, backgroundColor: c.borderSubtle },
  header: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 20, paddingBottom: 14 },
  title: { flex: 1, color: c.textPrimary, fontSize: 20, lineHeight: 30, fontWeight: '700' }, close: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  footer: { paddingTop: 12, paddingHorizontal: 20, gap: 8, backgroundColor: c.surface },
});
