'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { createLoopbackServer } = require('./ios-loopback-server.cjs');

for (const version of ['v1', 'v2', 'v3']) {
  test(`${version} native-share receipt and synthetic failures`, async (t) => {
    const server = createLoopbackServer();
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => new Promise((resolve) => { server.close(resolve); server.closeAllConnections(); }));
    const url = `http://127.0.0.1:${server.address().port}/api/${version}/native-share-ingestions`;
    const request = (authorization, body = '{"clientRequestId":"00000000-0000-4000-8000-000000000001","url":"https://www.instagram.com/p/test/"}') => fetch(url, {
      method: 'POST', redirect: 'manual', headers: { authorization, 'content-type': 'application/json', ...(version === 'v3' ? { 'x-pinpop-place-contract': 'neutral-v2' } : {}) }, body,
    });
    if (version === 'v3') for (const contract of [undefined, 'neutral-v1', 'unknown']) {
      const denied = await fetch(url, { method: 'POST', headers: { authorization: 'PinPopShare test-accepted', ...(contract ? { 'x-pinpop-place-contract': contract } : {}) }, body: '{}' });
      assert.equal(denied.status, 409);
    }
    const accepted = await request('PinPopShare test-accepted');
    assert.equal(accepted.status, 202);
    assert.equal(accepted.headers.get('cache-control'), 'no-store');
    assert.deepEqual(await accepted.json(), {
      acceptedAt: '2026-09-15T00:00:00Z', clientRequestId: '00000000-0000-4000-8000-000000000001',
      schemaVersion: 'native-share-ingestion-receipt.v1',
    });
    assert.equal((await request('PinPopShare bad')).status, 401);
    assert.equal((await request('PinPopShare test-unavailable')).status, 503);
    assert.equal((await request('PinPopShare test-redirect')).status, 307);
    const oversized = await request('PinPopShare test-too-large');
    assert.equal(Buffer.byteLength(await oversized.text()), 9000);
    assert.equal((await request('PinPopShare test-accepted', 'malformed')).status, 400);
    assert.equal((await fetch(url)).status, 404);
    assert.equal((await fetch(`${url}/unexpected`, { method: 'POST' })).status, 404);
  });
}

test('hybrid and historical manual requests keep their exact capability and unchanged receipt body', async t => {
  const server=createLoopbackServer(); server.listen(0,'127.0.0.1'); await once(server,'listening');
  t.after(()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections();}));
  const target=`http://127.0.0.1:${server.address().port}/api/v3/native-share-ingestions`;
  for(const [grant,capability,status] of [['test-hybrid','hybrid-v1',202],['test-hybrid',undefined,400],['test-manual',undefined,202],['test-manual','hybrid-v1',400]]) {
    const response=await fetch(target,{method:'POST',headers:{authorization:'PinPopShare '+grant,'content-type':'application/json','x-pinpop-place-contract':'neutral-v2',...(capability?{'x-pinpop-extraction-completion':capability}:{})},body:JSON.stringify({clientRequestId:'00000000-0000-4000-8000-000000000001',url:'https://www.instagram.com/p/test/'})});
    assert.equal(response.status,status); if(status===202) assert.equal((await response.json()).schemaVersion,'native-share-ingestion-receipt.v1');
  }
});
