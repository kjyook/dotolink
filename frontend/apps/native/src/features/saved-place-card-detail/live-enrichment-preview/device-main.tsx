import {useCallback, useEffect, useState} from 'react';
import {Pressable, SafeAreaView, ScrollView, Text, View} from 'react-native';
import {SafeAreaProvider} from 'react-native-safe-area-context';
import {PreviewDetail, type Bootstrap, type PreviewObservation} from './preview-detail';

// Test-only Release entry: original API bytes are consumed by production requesters/controllers.
// The loopback bootstrap contains locators and an ephemeral replay credential, never display facts.
export default function DevicePreview() {
  const [boot,setBoot]=useState<Bootstrap|null>(null),[error,setError]=useState('');
  const [index,setIndex]=useState(0),[mode,setMode]=useState('full');
  const [observation,setObservation]=useState<PreviewObservation|null>(null);
  const observe=useCallback((value:PreviewObservation|null)=>setObservation(previous=>JSON.stringify(previous)===JSON.stringify(value)?previous:value),[]);
  useEffect(()=>{let mounted=true;
    void fetch('https://localhost:19127/bootstrap',{cache:'no-store'}).then(async response=>{
      if(!response.ok)throw new Error('BOOTSTRAP_FAILED');const value=await response.json() as Bootstrap;
      if(!['https://api.example.test','https://api.pinpop-local.test'].includes(value.origin)||!value.cards.length)throw new Error('BOOTSTRAP_INVALID');
      if(mounted)setBoot(value);
    }).catch(()=>{if(mounted)setError('검증 데이터 연결 실패');});
    return()=>{mounted=false;};
  },[]);
  if(!boot)return <SafeAreaView><Text accessibilityLabel="preview-loading">{error||'검증 데이터 로딩'}</Text></SafeAreaView>;
  const card=boot.cards[index]!;
  return <SafeAreaProvider><SafeAreaView style={{flex:1,backgroundColor:'#f6f1e9'}}>
    <View style={{paddingHorizontal:8,paddingBottom:4}}>
      <ScrollView horizontal><View style={{flexDirection:'row',gap:8}}>
        {boot.cards.map((value,i)=><Pressable accessibilityRole="button" accessibilityLabel={'case-'+value.key} key={value.key} onPress={()=>setIndex(i)}><Text>{value.label}</Text></Pressable>)}
      </View></ScrollView>
      <View style={{flexDirection:'row',gap:16}}>{['full','sheet'].map(value=><Pressable key={value} accessibilityRole="button" accessibilityLabel={'mode-'+value} onPress={()=>setMode(value)}><Text>{value==='full'?'전체 상세':'지도 상세'}</Text></Pressable>)}</View>
      <Text testID="preview-observation" accessibilityLabel="preview-observation" accessibilityValue={{text:JSON.stringify(observation)}} style={{fontSize:9}}>{observation?.phase ?? '연결 중'} · {observation?.selectionEvents.length ?? 0}</Text>
    </View>
    <View style={{flex:1}}><PreviewDetail key={card.cardId} boot={boot} card={card} mode={mode} visible onObservation={observe}/></View>
  </SafeAreaView></SafeAreaProvider>;
}
