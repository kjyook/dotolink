const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const {execFileSync} = require('node:child_process');
const {runPreview} = require('./browser.cjs');
const {digest} = require('./browser-observations.cjs');
const root = path.resolve(__dirname,'../../../../../../..');
const git = (...args) => execFileSync('git',args,{cwd:root,encoding:'utf8'}).trim();
async function replay(privateData,sharedData) {

 assert.equal(privateData.manifest.sourceSha,sharedData.manifest.sourceSha);
 const output=path.join(root,'backend/build/native-enrichment-preview',crypto.randomUUID());fs.mkdirSync(output,{recursive:true,mode:0o700});
 const bundle=path.join(output,'preview.mjs'),nonce=crypto.randomUUID();
 execFileSync(process.execPath,[path.join(__dirname,'bundle.cjs'),bundle,nonce],{cwd:root,stdio:'pipe',timeout:60000});
 assert.match(fs.readFileSync(path.join(output,'.bundle-cleanup-'+nonce),'utf8'),new RegExp('^BUNDLE_CLOSED '+nonce+' [0-9]+\n$'));
 const script=fs.readFileSync(bundle),apiOrigin='https://api.example.test',imageOrigin='https://images.pinpop.test';
 const base=privateData.manifest.scenarios['structured-reader'],fallback=privateData.manifest.scenarios.direct;
 // Shared artifacts do not export a base-card GET. Compose the independently exported
 // base-card fixture for the SAME public place, keeping both owner IDs/epochs explicit.
 // This is a screen composition test, not proof of one authenticated backend session.
 assert.equal(privateData.json('structured-detail.json').detail.detail.place.placeId,sharedData.json('ready-detail.json').items[0].publicPlaceId);
 const reports=[];
 for(const mode of ['private','shared']) {
  const m=sharedData.manifest;
  const cards=mode==='private'?[{key:'structured',cardId:base.cardId,dataEpoch:base.dataEpoch,label:'구조화 정보'},{key:'fallback-zero',cardId:fallback.cardId,dataEpoch:fallback.dataEpoch,label:'상세 fallback·사진 없음'}]
   :[{key:'shared',cardId:m.cardId,dataEpoch:m.dataEpoch,detailCardId:base.cardId,detailEpoch:base.dataEpoch,label:'공용 정보'}];
  const token='pp_at_v1.'+crypto.randomBytes(32).toString('base64url');
  const boot={origin:apiOrigin,mode,imageOrigin,accessToken:token,principalEpoch:1,cards};
  const requests=[], blocked=[];
  let sharedDetailFile='ready-detail.json';
  const serve=(req,res)=>{
   const target=new URL(req.url,'http://localhost'),targetHost=target.searchParams.get('host'),pathname=target.pathname;
   const respond=(body,type='application/json')=>{res.writeHead(200,{'Content-Type':type,'Cache-Control':'no-store','Content-Length':body.length});res.end(body);};
   if(pathname==='/')return respond(Buffer.from('<!doctype html><html lang="ko"><meta charset="utf-8"><div id="root"></div><script type="module" src="/preview.mjs"></script></html>'),'text/html');
   if(pathname==='/preview.mjs')return respond(script,'application/javascript');
   if(pathname==='/bootstrap')return respond(Buffer.from(JSON.stringify(boot)));
   if(pathname.startsWith('/api/') && req.headers.authorization!=='Bearer '+token){res.writeHead(401);res.end();return;}
   requests.push({path:pathname,projection:req.headers['x-pinpop-enrichment-projection'],contract:req.headers['x-pinpop-enrichment-contract']});
   if(pathname.startsWith('/api/v2/saved-place-card-details/')) {
    assert.equal(req.headers['x-pinpop-enrichment-projection'],'naver-direct-v2');
    const id=pathname.split('/').at(-1),file=id===base.cardId?'structured-detail.json':id===fallback.cardId?'ready-review-detail.json':null;
    if(file)return respond(privateData.files.get(file));
   }
   if(pathname==='/api/v2/saved-place-card-images/query' || pathname==='/api/v2/saved-place-card-enrichment/query') {
    const chunks=[];req.on('data',c=>chunks.push(c));req.on('end',()=>{
     try { const body=JSON.parse(Buffer.concat(chunks));
     if(pathname==='/api/v2/saved-place-card-enrichment/query') {
      assert.equal(req.headers['x-pinpop-enrichment-contract'],'shared-place-v2');assert.deepEqual(body.cardIds,[m.cardId]);assert.equal(body.projection,'DETAIL');
      respond(sharedData.files.get(sharedDetailFile));
     } else {
      assert.equal(body.cardIds.length,1);assert.ok([base.cardId,fallback.cardId].includes(body.cardIds[0]));
      respond(privateData.files.get(body.cardIds[0]===base.cardId?'structured-images.json':'suppressed-images.json'));
     }
    } catch(error) {serverError=error;res.writeHead(500);res.end();}
    });return;
   }
   let id;
   if(targetHost===new URL(imageOrigin).host && /^\/place-images\/v1\/[0-9a-f-]+\.webp$/.test(pathname)) id=path.basename(pathname);
   else if(pathname.startsWith(`/api/v2/saved-place-cards/${m.cardId}/enrichment/images/`)) {
    assert.equal(req.headers['x-pinpop-enrichment-contract'],'shared-place-v1');id=path.basename(pathname)+'.webp';
   }
   if(id){const bytes=(mode==='shared'?sharedData:privateData).files.get(id);if(bytes)return respond(bytes,'image/webp');}
   res.writeHead(404);res.end();
  };
  let serverError;
  const server=http.createServer((req,res)=>{try{serve(req,res);}catch(e){serverError=e;res.writeHead(500);res.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const local='http://127.0.0.1:'+server.address().port;
  const photos=mode==='shared'?sharedData.json('ready-detail.json').items[0].images:privateData.json('structured-images.json').items[0].images;
  const data=mode==='shared'?sharedData:privateData;
  const expected=cards.map((card,index)=>({key:card.key,cardId:card.cardId,facts:[],requireSources:true,requireKeywords:index===0,requireStructuredFields:index===0,
   photos:index===0?photos.map(photo=>({...photo,sha256:data.manifest.files[photo.id+'.webp']})):[]}));
  const dir=path.join(output,mode);fs.mkdirSync(dir);
  try {
   const routeRequest=async route=>{
     const request=route.request(),url=new URL(request.url());
     if(![apiOrigin,imageOrigin].includes(url.origin)){blocked.push(url.origin);return route.abort();}
     const target=new URL(url.pathname+url.search,local);target.searchParams.set('host',url.host);
     // Fulfill exact loopback bytes at the original declared URL; never rewrite JSON/URLs.
     const headers={...request.headers()};delete headers.host;
     const result=await fetch(target,{method:request.method(),headers,body:request.postDataBuffer()??undefined,redirect:'error'});
     await route.fulfill({status:result.status,headers:Object.fromEntries(result.headers),body:Buffer.from(await result.arrayBuffer())});
    };
   const report=await runPreview({origin:apiOrigin,output:dir,nonce:crypto.randomUUID(),expected,negativeChecks:true,routeRequest});
   report.bootstrapSha256=digest(Buffer.from(JSON.stringify(boot)));
   reports.push({mode,...report});
   assert.equal(blocked.length,0);if(serverError)throw serverError;
   assert.equal(report.result,'PASS',JSON.stringify(report.cases.map(c=>({case:c.case,error:c.error})))+' '+report.error);
   assert.ok(report.negativeChecks.includes('wrong-hash'));assert.ok(report.negativeChecks.includes('wrong-photo'));assert.ok(report.negativeChecks.includes('no-movement'));
   if(mode==='shared')assert.ok(requests.some(r=>r.path.includes('/enrichment/images/')&&r.contract==='shared-place-v1'));
   for(const c of report.cases) {
    const positive=c.case!=='fallback-zero';
    assert.equal(c.detailBodySha256,mode==='shared'?sharedData.manifest.files['ready-detail.json']:privateData.manifest.files[positive?'structured-detail.json':'ready-review-detail.json']);
    assert.equal(c.imageMetadataBodySha256,mode==='shared'?sharedData.manifest.files['ready-detail.json']:privateData.manifest.files[positive?'structured-images.json':'suppressed-images.json']);
   }
   if(mode==='shared') {
    const failureDir=path.join(output,'expected-wrong-hash');fs.mkdirSync(failureDir);
    const wrong=[{...expected[0],photos:expected[0].photos.map((photo,index)=>index===0?{...photo,sha256:'0'.repeat(64)}:photo)}];
    const failure=await runPreview({origin:apiOrigin,output:failureDir,nonce:crypto.randomUUID(),expected:wrong,routeRequest});
    assert.equal(failure.verificationResult,'FAILED');assert.equal(failure.cleanup.result,'PASS');assert.equal(failure.result,'FAILED');
    assert.match(failure.cases[0].error,/BYTES_MISMATCH/);
    reports.push({mode:'expected-wrong-hash',...failure});

    // Replay the original current-contract pending response, not a fabricated zero-keyword graph.
    // This is information absent while collecting, not READY practical information with zero keywords.
    sharedDetailFile='pending-detail.json';
    const zero=[{...expected[0],requireSources:false,requireStructuredFields:false,requireKeywords:false,photos:[]}];
    const zeroDir=path.join(output,'shared-pending-zero');fs.mkdirSync(zeroDir);
    const zeroReport=await runPreview({origin:apiOrigin,output:zeroDir,nonce:crypto.randomUUID(),expected:zero,routeRequest});
    assert.equal(zeroReport.result,'PASS',JSON.stringify(zeroReport.cases));
    assert.equal(zeroReport.cases[0].detailBodySha256,sharedData.manifest.files[sharedDetailFile]);
    assert.equal(zeroReport.cases[0].imageMetadataBodySha256,sharedData.manifest.files[sharedDetailFile]);
    for(const view of zeroReport.cases[0].views) assert.deepEqual(view.text.keywords,{count:0,displayed:0});
    reports.push({mode:'shared-pending-zero',...zeroReport});

    const keywordDir=path.join(output,'required-positive-keyword-zero');fs.mkdirSync(keywordDir);
    const keywordFailure=await runPreview({origin:apiOrigin,output:keywordDir,nonce:crypto.randomUUID(),expected:zero.map(row=>({...row,requireKeywords:true})),routeRequest});
    assert.equal(keywordFailure.verificationResult,'FAILED');assert.equal(keywordFailure.cleanup.result,'PASS');assert.equal(keywordFailure.result,'FAILED');
    assert.equal(keywordFailure.cases[0].detailBodySha256,sharedData.manifest.files[sharedDetailFile]);
    assert.equal(keywordFailure.cases[0].error,'Required positive keywords missing');
    assert.deepEqual(keywordFailure.cases[0].views.map(view=>view.mode),['full','sheet']);
    for(const view of keywordFailure.cases[0].views){
     assert.equal(view.result,'FAILED');
     assert.ok(view.checks.some(check=>check.name==='PARKING-detail'&&check.result==='PASS'));
     assert.ok(view.checks.some(check=>check.name==='gallery-reset'&&check.result==='PASS'));
    }
    reports.push({mode:'required-positive-keyword-zero',...keywordFailure});

    const cleanupDir=path.join(output,'cleanup-ack-missing');fs.mkdirSync(cleanupDir);
    const cleanupNonce=crypto.randomUUID();
    const cleanupFailure=await runPreview({origin:apiOrigin,output:cleanupDir,nonce:cleanupNonce,expected:zero,routeRequest,omitCleanupAcknowledgement:true});
    assert.equal(cleanupFailure.verificationResult,'PASS');assert.equal(cleanupFailure.cleanup.result,'FAILED');assert.equal(cleanupFailure.result,'FAILED');
    assert.equal(fs.existsSync(path.join(cleanupDir,'.browser-cleanup-'+cleanupNonce)),false);
    reports.push({mode:'cleanup-ack-missing',fault:'Actual owner closed; test-only acknowledgement withheld',...cleanupFailure});
   }

  }finally{await new Promise(resolve=>server.close(resolve));}
 }
 fs.writeFileSync(path.join(output,'manifest.json'),JSON.stringify({sourceSha:git('rev-parse','HEAD'),sourceDirty:git('status','--porcelain','--untracked-files=all')!=='',producerSha:privateData.manifest.sourceSha,
  privateManifest:privateData.manifestSha256,sharedManifest:sharedData.manifestSha256,bundleSha256:digest(script),providerCalls:0,
  boundary:'Loopback browser composition; separate base-card/shared owners for the same public place. Not device or authentication proof.',reports},null,2));
 console.log('Browser evidence: '+output);
 return output;
}
module.exports={replay};
