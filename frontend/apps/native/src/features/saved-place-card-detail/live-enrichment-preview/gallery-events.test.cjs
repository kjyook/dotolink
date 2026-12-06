const {test} = require('node:test');
const assert = require('node:assert/strict');
const {createScrollSettler} = require('./gallery-events.cjs');
test('only settled observed movement emits momentum; no initial or invented offset', () => {
 const jobs = new Map(), seen = []; let id = 0;
 const bridge = createScrollSettler(e => seen.push(e.nativeEvent.contentOffset), f => {jobs.set(++id,f); return id;}, id => jobs.delete(id));
 const observe = x => bridge.observe({nativeEvent:{contentOffset:{x,y:0}}});
 observe(0); observe(NaN); assert.equal(jobs.size,0);
 observe(100); observe(200); assert.equal(jobs.size,1); assert.equal(seen.length,0);
 for(const f of jobs.values()) f(); jobs.clear();
 assert.deepEqual(seen,[{x:200,y:0}]); observe(200); assert.equal(jobs.size,0);
 observe(300); bridge.dispose(); assert.equal(jobs.size,0); observe(400); assert.equal(jobs.size,0);
});
