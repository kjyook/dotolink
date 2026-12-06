import type { ComponentPropsWithRef, ComponentType } from 'react';
import type { FlatList, ScrollView, TextInput } from 'react-native';
// These native scrollables expose the RN scroll/input methods used by this presentation.
// Keep bindings lazy so unopened map surfaces do not initialize the gesture runtime.
export const NativeMapSheetList = ((props: ComponentPropsWithRef<typeof FlatList>) => {
  const { BottomSheetFlatList } =
    require('@gorhom/bottom-sheet') as typeof import('@gorhom/bottom-sheet');
  const List = BottomSheetFlatList as unknown as ComponentType<typeof props>;
  return <List {...props} />;
}) as unknown as typeof FlatList;
export const NativeMapSheetInput = ((props: ComponentPropsWithRef<typeof TextInput>) => {
  const { BottomSheetTextInput } =
    require('@gorhom/bottom-sheet') as typeof import('@gorhom/bottom-sheet');
  const Input = BottomSheetTextInput as unknown as ComponentType<typeof props>;
  return <Input {...props} />;
}) as unknown as typeof TextInput;
export const NativeMapSheetScrollView = ((props: ComponentPropsWithRef<typeof ScrollView>) => {
  const { BottomSheetScrollView } =
    require('@gorhom/bottom-sheet') as typeof import('@gorhom/bottom-sheet');
  const Scroll = BottomSheetScrollView as unknown as ComponentType<typeof props>;
  return <Scroll {...props} />;
}) as unknown as typeof ScrollView;
// Android's horizontal content must participate in the sheet's native gesture arbitration.
export const NativeMapSheetHorizontalScrollView = ((props: ComponentPropsWithRef<typeof ScrollView>) => {
  const { ScrollView } =
    require('react-native-gesture-handler') as typeof import('react-native-gesture-handler');
  return <ScrollView {...props} />;
}) as unknown as typeof ScrollView;
