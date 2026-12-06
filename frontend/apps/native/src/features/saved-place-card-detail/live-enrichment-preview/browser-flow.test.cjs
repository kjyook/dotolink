const {test}=require('node:test');
const {artifacts}=require('./artifacts.cjs');

test('original DB/API artifacts -> actual Native private/shared whole/sheet and decoded gallery', {timeout:180000}, async () => {
 await require('./fixture-replay.cjs').replay(artifacts('naver-direct-flow'),artifacts('shared-enrichment-flow'));
});
