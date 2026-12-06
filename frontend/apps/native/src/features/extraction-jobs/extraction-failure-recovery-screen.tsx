import {useEffect} from 'react';
import {AccessibilityInfo, StyleSheet, View} from 'react-native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {Button, Text} from '../../components/ui';
import { translateText } from '../../components/ui/localization';

export function ExtractionFailureRecoveryScreen({available,instagramAgeRestricted,onDirectFind,onClose}: Readonly<{
  instagramAgeRestricted?: boolean; available: boolean; onDirectFind(): void; onClose(): void;
}>) {
  const insets=useSafeAreaInsets();
  const title = instagramAgeRestricted ? '연령 제한으로 게시물 사진을 읽을 수 없어요.' : '정확한 장소를 찾지 못했어요.';
  const body = instagramAgeRestricted ? '다른 공개 게시물 링크로 시도해 주세요.' : '직접 찾기로 장소를 찾아 저장해주세요.';
  useEffect(() => {
    AccessibilityInfo.announceForAccessibility(translateText(title) + ' ' + translateText(body));
  }, [title, body]);
  return <View style={[styles.root,{paddingTop:insets.top+32,paddingBottom:insets.bottom+24}]} accessibilityViewIsModal>
    <Text accessibilityRole="header" style={styles.title}>{translateText(title)}</Text>
    <Text style={styles.body}>{translateText(body)}</Text>
    {available ? <Button label="직접 찾기" onPress={onDirectFind}/> :
      <Text accessibilityRole="alert" style={styles.body}>현재 직접 찾기를 사용할 수 없어요. 진행 중인 저장을 확인한 뒤 다시 시도해 주세요.</Text>}
    <Button label="닫기" variant="secondary" onPress={onClose}/>
  </View>;
}
const styles=StyleSheet.create({root:{flex:1,backgroundColor:'#F7F3EC',paddingHorizontal:24,gap:20,justifyContent:'center'},
  title:{fontSize:22,fontWeight:'700',lineHeight:30},body:{fontSize:16,lineHeight:24}});
