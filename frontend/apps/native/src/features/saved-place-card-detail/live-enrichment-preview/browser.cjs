const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const observations = require('./browser-observations.cjs');
const evidence = require('./evidence.cjs');
const {createRequire} = require('node:module');
const native = path.resolve(__dirname, '../../../..');
const root = path.resolve(native, '../../..');
const {chromium} = createRequire(path.join(root, 'frontend/apps/web/package.json'))('@playwright/test');
// Independent test oracle over the actual observed owner JSON, never a replacement response.
function expectedSources(response) {
 const graph = response?.enrichment?.graph ?? response?.enrichment;
 if (!graph || !['READY', 'PARTIAL'].includes(graph.status)) return [];
 const labels = {MENU: '메뉴', PRICE: '가격', PARKING: '주차', BUSINESS_HOURS: '운영시간'};
 const emissions = [];
 for (const [field, label] of Object.entries(labels)) {
  for (const id of graph.fields[field].factIds) emissions.push([label, graph.facts.find(fact => fact.id === id).citationIds]);
  for (const conflict of graph.conflicts.filter(value => value.field === field && value.selectionReason === 'UNRESOLVED'))
   for (const alternative of conflict.alternatives) emissions.push([label, alternative.citationIds]);
 }
 for (const keyword of graph.keywords) emissions.push(['장소 키워드', keyword.citationIds]);
 if (graph.description) emissions.push(['장소 소개', graph.description.citationIds]);
 const origins = new Map();
 for (const [item, ids] of emissions) for (const id of ids) {
  const citation = graph.citations.find(value => value.id === id); if (!citation) throw new Error('unresolved citation');
  const previous = origins.get(citation.sourceOrigin) ?? {citations: [], items: new Set()};
  previous.items.add(item); previous.citations.push(citation); origins.set(citation.sourceOrigin, previous);
 }
 return [...origins].map(([id, value]) => {
  const domain = new URL(id).hostname;
  const label = value.citations.some(citation => citation.sourceKind === 'NAVER_PLACE_OBSERVATION') ? '네이버 장소 정보'
   : ['blog.naver.com', 'm.blog.naver.com'].includes(domain) ? '네이버 블로그' : domain.endsWith('.tistory.com') ? '티스토리' : '웹 자료';
  const latest = Math.max(...value.citations.map(citation => Date.parse(citation.observedAt)));
  return {id, domain, label, items: [...value.items], checkedOn: new Intl.DateTimeFormat('sv-SE', {timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit'}).format(latest)};
 });
}
function canonicalSources(sources) {return sources.map(source => ({id: source.id, label: source.label, domain: source.domain, items: [...source.items].sort(), checkedOn: source.checkedOn})).sort((a,b) => a.id.localeCompare(b.id));}
async function assertSourceDom(page, sources) {
 for (const source of sources) {
  const dom = page.getByTestId('place-information-sources').getByText(source.domain, {exact: true}).locator('..');
  if (await dom.getByText(source.label, {exact: true}).count() !== 1 || await dom.getByText('최근 확인일: ' + source.checkedOn, {exact: true}).count() !== 1) throw new Error('source DOM metadata mismatch');
  const items = (await dom.getByText(/^참고 항목:/).innerText()).replace(/^참고 항목: /, '').split(' · ').sort();
  if (JSON.stringify(items) !== JSON.stringify([...source.items].sort())) throw new Error('source DOM contributions mismatch');
 }
}
async function runPreview({origin, output, nonce, expected, routeRequest, negativeChecks = false, omitCleanupAcknowledgement = false}) {
 let terminating = false, expectedClosing = false, signalSeen = false, unexpectedExit = false;
 let browser, server, owner, ownerClosed;
 const onSignal = async () => {
  signalSeen = true; if (terminating) return; terminating = true;
  try {await server?.close();} finally {process.exit(143);}
 };
 for (const signal of ['SIGTERM','SIGINT']) process.once(signal,onSignal);
 const report = {negativeChecks: [], schemaVersion: 'pinpop-live-native-preview.v1', cases: [], errors: 0, blockedExternalRequests: 0, toggleRequests: 0, sheetReentry: 'NOT_CHECKED'};
 let failed = false;
 try {
  // Keep the public BrowserServer owner: client Browser.close can swallow TargetClosedError.
  server = await chromium.launchServer({host: '127.0.0.1', port: 0, headless: true, args: ['--use-mock-keychain', '--password-store=basic']});
  owner = server.process();
  if (!owner || !Number.isSafeInteger(owner.pid) || owner.pid <= 0 || owner.exitCode !== null || owner.signalCode !== null) throw new Error('Browser owner not observable');
  ownerClosed = new Promise(resolve => owner.once('close', (code, signal) => {if (!expectedClosing) unexpectedExit = true; resolve({code, signal});}));
  browser = await chromium.connect(server.wsEndpoint());
  browser.on('disconnected', () => {if (!expectedClosing) unexpectedExit = true;});
  if (!browser.isConnected()) throw new Error('Browser owner disconnected');
  const context = await browser.newContext({ignoreHTTPSErrors: true, viewport: {width: 390, height: 844}, deviceScaleFactor: 1});
  const page = await context.newPage(), requests = [], bytes = new Map(), imageMetadata = new Map(), details = new Map(), sourceExpectations = new Map(), reads = [];
  await context.route('**/*', route => {
   if (routeRequest) return routeRequest(route);
   if (new URL(route.request().url()).origin !== origin) {report.blockedExternalRequests++; return route.abort();}
   return route.continue();
  });
  page.on('pageerror', error => {report.errors++; report.error = error.message;});
  page.on('request', request => {requests.push(new URL(request.url()).pathname);});
  page.on('response', response => {
   const pathname = new URL(response.url()).pathname;
   if (pathname.startsWith('/api/v2/saved-place-card-details/') && response.status() === 200) {
    reads.push(response.body().then(body => details.set(pathname.split('/').at(-1), {body: JSON.parse(body.toString('utf8')), sha256: crypto.createHash('sha256').update(body).digest('hex')})).catch(() => {report.errors++;}));
    return;
   }
   if (pathname === '/api/v2/saved-place-card-enrichment/query' && response.status() === 200) {
    reads.push(response.body().then(body => {
     const sha256 = observations.digest(body);
     for (const row of JSON.parse(body.toString('utf8')).items) {
      details.set(row.cardId, {body:row,sha256}); imageMetadata.set(row.cardId,{images:row.images,sha256});
     }
    }).catch(() => {report.errors++;})); return;
   }
   if (pathname === '/api/v2/saved-place-card-images/query' && response.status() === 200) {
    reads.push(response.body().then(body => {
     const sha256 = crypto.createHash('sha256').update(body).digest('hex');
     for (const row of JSON.parse(body.toString('utf8')).items) imageMetadata.set(row.cardId, {images: row.images, sha256});
    }).catch(() => {report.errors++;})); return;
   }
   if (!pathname.startsWith('/place-images/') && !pathname.includes('/enrichment/images/')) return;
   reads.push(response.body().then(body => bytes.set(response.url(), {sha256: crypto.createHash('sha256').update(body).digest('hex'), bytes: body.length})).catch(() => {report.errors++;}));
  });
  await page.goto(origin, {waitUntil: 'networkidle', timeout: 20000});
  for (const row of expected) {
   const observed = {case: row.key, result: 'FAILED', checks: [], views: []}; report.cases.push(observed);
   try {
    await page.locator('[data-case="' + row.key + '"]').click({timeout: 10000});
    await page.waitForFunction(key => window.__PINPOP_LIVE_PREVIEW__?.card === key && ['READY', 'PARTIAL', 'FAILED', 'ENRICHMENT_ABSENT'].includes(window.__PINPOP_LIVE_PREVIEW__?.phase) && window.__PINPOP_LIVE_PREVIEW__?.imagesPhase === 'success', row.key, {timeout: 20000});
    await Promise.all(reads);
    const current = await page.evaluate(() => window.__PINPOP_LIVE_PREVIEW__);
    if (current.phase === 'FAILED') throw new Error('DETAIL_CONTROLLER_FAILED');
    const owner = details.get(row.cardId); if (!owner) throw new Error('actual owner response missing');
    const sources = expectedSources(owner.body); sourceExpectations.set(row.key, sources);
    await observations.collectCheck(observed.checks,'source-projection',async()=>{
     if(row.requireSources&&!sources.length)throw new Error('required positive sources missing');
     if(JSON.stringify(canonicalSources(current.sources))!==JSON.stringify(canonicalSources(sources)))throw new Error('source projection mismatch');
    });
    observed.detailBodySha256 = owner.sha256;
    const metadata = imageMetadata.get(row.cardId); if (!metadata) throw new Error('actual image owner response missing');
    observed.imageMetadataBodySha256 = metadata.sha256; observed.photoEvidence = [];
    await observations.collectCheck(observed.checks,'photo-identities',async()=>{if(JSON.stringify(current.photoIds)!==JSON.stringify(row.photos.map(photo=>photo.id)))throw new Error('photo identity mismatch');});
    const body = (await page.locator('body').innerText()).normalize('NFKC').replace(/\s+/g, ' ');
    await observations.collectCheck(observed.checks,'facts',async()=>{if(row.facts.some(value=>!body.includes(value.normalize('NFKC').replace(/\s+/g,' '))))throw new Error('displayed fact mismatch');});

    for (const mode of ['full','sheet']) {
     const view={mode,photoEvidence:[],checks:[],result:'FAILED'};observed.views.push(view);
     await observations.collectCheck(observed.checks,mode+'-view',async()=>{
     await page.locator(`[data-mode="${mode}"]`).click();
     await page.waitForLoadState('networkidle'); await Promise.all(reads);
     await observations.collectCheck(view.checks,'gallery-reset',async()=>{if (row.photos.length > 1) {
      const currentIndex=await page.getByLabel('사진 갤러리',{exact:true}).evaluate(e => Math.round(e.scrollLeft / e.clientWidth));
      if(currentIndex!==0) await observations.scrollGallery(page,0,row.photos[0].id);
     }});
     for(let index=0;index<row.photos.length;index++) {
      await observations.collectCheck(view.checks,'photo-'+(index+1),async()=>{
      if(index) view.movement=await observations.scrollGallery(page,index,row.photos[index].id);
      await page.waitForLoadState('networkidle'); await Promise.all(reads);
      const photo=row.photos[index];
      view.photoEvidence.push(await observations.verifyPhoto(page,photo,index,row.photos.length,metadata.images.find(p=>p.id===photo.id),bytes));
      await page.screenshot({path:path.join(output,`${row.key}-${mode}-photo-${index+1}.png`)});
      if(negativeChecks && index===0 && row.photos.length>1) {
       const rejects=async(label,work)=>{try{await work();}catch{report.negativeChecks.push(label);return;}throw new Error('NEGATIVE_NOT_DETECTED:'+label);};
       await rejects('wrong-hash',()=>observations.verifyPhoto(page,{...photo,sha256:'0'.repeat(64)},index,row.photos.length,metadata.images[index],bytes));
       await rejects('wrong-photo',()=>observations.verifyPhoto(page,{...photo,id:row.photos[1].id},index,row.photos.length,metadata.images[index],bytes));
       await rejects('no-movement',()=>observations.verifyPhoto(page,row.photos[1],1,row.photos.length,metadata.images[1],bytes));
      }
      });
     }
     view.text=await observations.verifyText(page,owner.body,mode,Boolean(row.requireKeywords),Boolean(row.requireStructuredFields),field => page.screenshot({path:path.join(output,`${row.key}-${mode}-${field}-detail.png`),fullPage:true}));
     view.checks.push(...view.text.checks);
     await page.screenshot({path:path.join(output,`${row.key}-${mode}-summary.png`),fullPage:true});
     await observations.collectCheck(view.checks,'sheet-sources',async()=>{if(mode==='sheet' && sources.length) {
      const expand=page.getByRole('button',{name:'정보 출처 펼치기',exact:true});
      await expand.scrollIntoViewIfNeeded(); await page.waitForLoadState('networkidle');
      const before=requests.length;await expand.click();await assertSourceDom(page,sources);
      await page.screenshot({path:path.join(output,`${row.key}-sheet-sources.png`),fullPage:true});
      await page.locator('[data-sheet-visible="true"]').click();
      if(await page.getByRole('button',{name:'정보 출처 접기',exact:true}).count()) throw new Error('hidden sheet disclosure');
      await page.locator('[data-sheet-visible="false"]').click();await expand.waitFor();
      if(requests.length!==before)throw new Error('sheet reentry IO');
      report.sheetReentry='COLLAPSED';
     }});
     view.result=view.checks.some(check=>check.result==='FAILED')?'FAILED':'PASS';
     });
    }
    await observations.collectCheck(observed.checks,'full-sources',async()=>{
    await page.locator('[data-mode="full"]').click();
    const expand = page.getByRole('button', {name: '정보 출처 펼치기', exact: true});
    if (!current.sources.length) {
     if (await page.getByTestId('place-information-sources').count()) throw new Error('empty sources visible');
    } else {
     await expand.scrollIntoViewIfNeeded(); await page.waitForLoadState('networkidle');
     const before = requests.length; await expand.click();
     await page.getByRole('button', {name: '정보 출처 접기', exact: true}).waitFor();
     await assertSourceDom(page, sources);
     await page.screenshot({path: path.join(output, row.key + '-sources.png'), fullPage: true});
     await page.getByRole('button', {name: '정보 출처 접기', exact: true}).click();
     await expand.waitFor();
     if (requests.length !== before) throw new Error('disclosure IO');
     await expand.click(); // The next card must reset this expanded state through its actual context key.
    }
    });
    const failures=[...observed.checks,...observed.views.flatMap(view=>view.checks)].filter(check=>check.result==='FAILED');
    if(failures.length){failed=true;observed.error=failures[0].error;}
    Object.assign(observed, {result: failures.length?'FAILED':'PASS', phase: current.phase, photos: current.photoIds.length, sources: current.sources, toggleRequests: 0});
   } catch (error) {for(const mode of ['full','sheet'])if(!observed.views.some(view=>view.mode===mode))observed.views.push({mode,result:'NOT_RUN',reason:'case-setup-failed'});failed = true; observed.error = error.message; observed.diagnostics = await page.evaluate(() => ({gallery: [...document.querySelectorAll('[aria-label="사진 갤러리"]')].map(e => ({scroll:e.scrollLeft,width:e.clientWidth,scrollWidth:e.scrollWidth,overflow:getComputedStyle(e).overflowX,children:[...e.children].map(c=>({width:c.clientWidth,scrollWidth:c.scrollWidth,rect:c.getBoundingClientRect().toJSON()}))})), buttons: [...document.querySelectorAll('[role="button"]')].map(e=>e.getAttribute('aria-label')), state: window.__PINPOP_LIVE_PREVIEW__})).catch(() => null); await page.screenshot({path: path.join(output, row.key + '-failed.png'), fullPage: true}).catch(() => {});}
  }
  await Promise.all(reads); report.requestPaths = requests;
 } catch (error) {failed = true; report.errors++; report.error = error.message;}
 finally {
  report.result = failed || report.errors || report.blockedExternalRequests ? 'FAILED' : 'PASS';
  const final = await evidence.finishEvidence(output, report, async () => {
   if (!owner || owner.exitCode !== null || owner.signalCode !== null || !browser?.isConnected()) unexpectedExit = true;
   expectedClosing = true;
   if (!server || !owner || !ownerClosed) throw new Error('Browser cleanup UNCONFIRMED');
   await server.close(); // Direct owner close still requires the actual child close and temp cleanup.
   const stopped = await ownerClosed;
   await browser?.close();
   if (signalSeen || unexpectedExit || stopped.code !== 0 || stopped.signal !== null || owner.exitCode !== 0 || owner.signalCode !== null) throw new Error('Browser cleanup UNCONFIRMED');
   // Test-only fault: the real owner has stopped, but the required acknowledgement is missing.
   if (omitCleanupAcknowledgement) return {confirmed: false};
   fs.writeFileSync(path.join(output, '.browser-cleanup-' + nonce), 'BROWSER_CLOSED ' + nonce + ' ' + process.pid + '\n', {flag: 'wx', mode: 0o600});
   return {confirmed: true};
  });
  for (const signal of ['SIGTERM','SIGINT']) process.removeListener(signal,onSignal);
  return final;
 }
}
module.exports = {runPreview};
if (require.main === module) (async () => {
 const origin=process.argv[2],output=process.argv[3],nonce=process.argv[4];
 if(process.argv.length!==5 || !/^https:\/\/localhost:[0-9]+$/.test(origin) || !path.isAbsolute(output) || !/^[a-f0-9-]{36}$/.test(nonce??'')) throw new Error('Private local preview required');
 const chunks=[];let length=0;for await(const chunk of process.stdin){length+=chunk.length;if(length>262144)throw new Error('Expected observation limit');chunks.push(chunk);}
 const expected=JSON.parse(Buffer.concat(chunks).toString('utf8'));
 if(!Array.isArray(expected)||!expected.length||expected.length>10)throw new Error('Fixed input observations required');
 const result=await runPreview({origin,output,nonce,expected});if(result.result!=='PASS')process.exitCode=1;
})().catch(error => {console.error('Native preview verification failed:',error.message);process.exitCode=1;});
