import {Modal, Pressable, ScrollView, View} from 'react-native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import type {NeutralCandidate, NeutralIdentityChoice} from '@pinpop/shared';
import {Text} from '../../components/ui';
import {translateText} from '../../components/ui/localization';
/** Identity is selected before proof issuance; this never chooses a description. */
export function IdentityChoiceSheet({candidate, onChoose, onClose}: {candidate: NeutralCandidate; onChoose: (choice: NeutralIdentityChoice) => void; onClose: () => void}) {
  const insets = useSafeAreaInsets();
  return <Modal visible animationType="slide" onRequestClose={onClose}><View accessibilityViewIsModal style={{flex: 1, paddingTop: insets.top + 16, paddingBottom: insets.bottom + 16, paddingHorizontal: 20, backgroundColor: '#fff'}}>
    <Text accessibilityRole="header">어떤 장소로 저장할까요?</Text><Text translate={false}>{candidate.name}</Text>
    <Text>같은 장소라면 기존 카드에 연결하고, 다른 장소라면 새로 저장해 주세요.</Text>
    <ScrollView>{candidate.identityOptions.map(option => <Pressable key={option.placeId} accessibilityRole="button" accessibilityLabel={`${option.name}, ${option.address}, ${translateText('기존 장소에 연결')}`} style={{paddingVertical: 20}} onPress={() => onChoose({kind: 'EXISTING', placeId: option.placeId, cardId: option.cardId, expectedRevision: option.revision})}>
      <Text translate={false}>{option.name}</Text><Text translate={false}>{option.address}</Text><Text>기존 장소에 연결</Text></Pressable>)}</ScrollView>
    <Pressable accessibilityRole="button" onPress={() => onChoose({kind: 'NEW'})} style={{padding: 16}}><Text>다른 장소로 새로 저장</Text></Pressable>
    <Pressable accessibilityRole="button" onPress={onClose} style={{padding: 16}}><Text>취소</Text></Pressable>
  </View></Modal>;
}
