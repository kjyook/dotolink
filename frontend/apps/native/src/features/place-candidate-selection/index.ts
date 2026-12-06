export * from './dev-fixture-options';
export * from './dev-fixtures';
export * from './logging-sink';
export * from './mentor-demo-place-candidate-screen';
export * from './place-candidate-selection-app';
export * from './place-candidate-tutorial-preview';
export * from './resolution-model';
export * from './resolution-request';
export * from './selection-state';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
