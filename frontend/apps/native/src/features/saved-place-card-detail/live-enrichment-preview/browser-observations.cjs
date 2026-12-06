const crypto = require('node:crypto');
const imageObservation = require('./image-observations.cjs');
const evidence = require('./evidence.cjs');
const digest = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
async function scrollGallery(page, nextIndex, expectedId) {
 const gallery = page.getByLabel('사진 갤러리', {exact: true});
 await gallery.scrollIntoViewIfNeeded();
 const before = await gallery.evaluate(e => e.scrollLeft);
 await gallery.evaluate((e, index) => Element.prototype.scrollTo.call(e, {left: e.clientWidth * index, behavior: 'instant'}), nextIndex);
 await page.waitForFunction(id => window.__PINPOP_LIVE_PREVIEW__?.selectedImageId === id, expectedId, {timeout:5000});
 const after = await gallery.evaluate(e => e.scrollLeft);
 if (before === after) throw new Error('GALLERY_NO_MOVEMENT');
 return {before, after};
}
async function verifyPhoto(page, photo, index, count, metadata, bytes) {
 const selected = await page.evaluate(() => window.__PINPOP_LIVE_PREVIEW__);
 evidence.assertSelection(selected,photo.id);
 if (!metadata || metadata.id !== photo.id || metadata.url !== photo.url) throw new Error('PHOTO_OWNER_ID_MISMATCH');
 if (count > 1 && await page.getByLabel('사진 갤러리', {exact:true}).evaluate(e => Math.round(e.scrollLeft / e.clientWidth)) !== index) throw new Error('GALLERY_INDEX_MISMATCH');
 const surface = page.getByRole('img', {name: `${metadata.label}, 총 ${count}장 중 ${index + 1}번째`, exact:true}).and(page.locator('[role="img"]'));
 await surface.waitFor({state:'visible',timeout:5000}); await surface.scrollIntoViewIfNeeded();
 const rendered = await surface.evaluate(async element => {
  const image = element.querySelector('img');
  if (!image) throw new Error('DISPLAY_IMAGE_MISSING');
  await image.decode();
  const uri = image.currentSrc;
  // RN-web paints this decoded source as a background; check the painted node too.
  const paint = [...element.querySelectorAll('*')].find(node => {
   const bg = getComputedStyle(node).backgroundImage;
   return bg !== 'none' && bg.slice(5,-2) === uri;
  });
  if (!paint || !image.complete || image.naturalWidth <= 0) throw new Error('DISPLAY_DECODE_MISSING');
  for (let node=paint; node; node=node.parentElement) {
   const style=getComputedStyle(node);
   if (style.display==='none' || style.visibility==='hidden' || Number(style.opacity)===0) throw new Error('DISPLAY_NOT_PAINTED');
   if (node===element) break;
  }
  const rect=paint.getBoundingClientRect();
  if (rect.width<=0 || rect.height<=0 || rect.right<=0 || rect.left>=innerWidth || rect.bottom<=0 || rect.top>=innerHeight) throw new Error('DISPLAY_OUTSIDE_VIEWPORT');
  return {uri,width:image.naturalWidth,height:image.naturalHeight};
 });
 const fetched = bytes.get(photo.url);
 let displayed;
 if (rendered.uri.startsWith('data:image/webp;base64,')) {
  const actual = Buffer.from(rendered.uri.slice('data:image/webp;base64,'.length),'base64');
  displayed={sha256:digest(actual),bytes:actual.length};
 } else {
  if (rendered.uri !== photo.url) throw new Error('DISPLAY_URI_MISMATCH');
  displayed=bytes.get(rendered.uri);
 }
 if (!displayed || displayed.sha256 !== photo.sha256 || displayed.bytes !== fetched?.bytes) throw new Error('DISPLAY_BYTES_MISMATCH');
 return {...imageObservation(metadata,rendered,photo.sha256,fetched), displayedSha256:displayed.sha256, uriKind:rendered.uri.startsWith('data:')?'data':'https', selectedImageId:selected.selectedImageId};
}
// Observe the actual row after native Modal animation/scroll; never change styles or DOM.
async function observePaintedRow(locator) {
 await locator.waitFor({state:'visible',timeout:5000});
 await locator.scrollIntoViewIfNeeded({timeout:5000});
 return locator.evaluate(async element => {
  const deadline=performance.now()+5000;let previous='',stableSince=0;
  for (;;) {
   const rect=element.getBoundingClientRect(),now=performance.now();
   let painted=rect.width>0 && rect.height>0 && rect.top>=0 && rect.left>=0 && rect.bottom<=innerHeight && rect.right<=innerWidth;
   for(let node=element;node;node=node.parentElement) {
    const style=getComputedStyle(node);
    if(style.display==='none'||style.visibility==='hidden'||Number(style.opacity)<0.99) painted=false;
   }
   const hit=document.elementFromPoint(rect.left+rect.width/2,rect.top+rect.height/2);
   painted=painted && hit!==null && (element===hit || element.contains(hit));
   const position=[rect.x,rect.y,rect.width,rect.height].map(n=>Math.round(n*10)/10).join(',');
   if(!painted || position!==previous) stableSince=now;
   if(painted && now-stableSince>=120) return {x:rect.x,y:rect.y,width:rect.width,height:rect.height,unoccluded:true,stableMilliseconds:now-stableSince};
   if(now>=deadline) throw new Error('DETAIL_ROW_NOT_PAINTED_OR_STABLE');
   previous=position;await new Promise(resolve=>requestAnimationFrame(resolve));
  }
 });
}
function payload(response) {return response?.enrichment?.graph ? response.enrichment : response;}
async function collectCheck(checks, name, work) {
 try {const value=await work();checks.push({name,result:'PASS'});return value;}
 catch(error) {checks.push({name,result:'FAILED',error:error.message});return undefined;}
}
async function verifyText(page, response, mode, positive, requireStructured = false, captureDetail = async () => {}) {
 const value=payload(response),graph=value.enrichment ?? value.graph,checks=[],summaries=[],details=[];
 const keywords=await collectCheck(checks,'keywords',async()=>{
  const keyword=evidence.keywordLine(response);let line='';
  if(keyword.line && mode==='full') line=await page.getByText(keyword.line,{exact:true}).first().innerText({timeout:5000});
  else if(keyword.line) {
   const shown=[];
   for(const word of graph.keywords.slice(0,3)) {
    const actual=await page.getByTestId('naver-direct-information').getByText(word.text,{exact:true}).innerText({timeout:5000});
    shown.push(actual.startsWith('#')?actual:'#'+actual);
   }
   line=shown.join(' · ');
  }
  return evidence.assertKeywords(response,line,positive);
 });
 await collectCheck(checks,'structured-contract',async()=>evidence.assertStructured(value,requireStructured));
 const labels={MENU:'메뉴',PRICE:'가격',BUSINESS_HOURS:'운영시간',PARKING:'주차'};
 for(const [field,label] of Object.entries(labels)) {
  await collectCheck(checks,field+'-summary',async()=>{
   const summary=value.fieldSummaries?.[field]?.text;
   if(summary) {await page.getByText(summary,{exact:true}).first().waitFor({state:'visible',timeout:5000});summaries.push(field);}
  });
  let opened=false;
  await collectCheck(checks,field+'-detail',async()=>{
   const facts=graph?.fields?.[field]?.factIds.map(id=>graph.facts.find(f=>f.id===id)) ?? [];
   if(!facts.length)return;
   const names=mode==='sheet'?[`${label} 펼치기`]:field==='BUSINESS_HOURS'?['영업시간 전체 보기']:[`${label} 정보 펼치기`];
   let trigger;
   for(const name of names) {const candidate=page.getByRole('button',{name,exact:true});if(await candidate.count()) {trigger=candidate;break;}}
   if(!trigger)throw new Error('DETAIL_DISCLOSURE_MISSING:'+field);
   await trigger.scrollIntoViewIfNeeded();await trigger.click();opened=true;
   const paintedRows=[];
   for(const fact of facts) {
    const row=value.practicalDetails?.[field]?.find(r=>r.factId===fact.id);
    const text=!row?fact.value:'priceText' in row?`${row.menuName} - ${row.priceText}`:'menuName' in row?row.menuName:`${row.label}: ${row.value}`;
    const rowDom=page.getByLabel(text,{exact:true});
    const actualRow=mode==='full' && await rowDom.count()?rowDom.first():page.getByText(text,{exact:true}).first();
    paintedRows.push(await observePaintedRow(actualRow));
   }
   await captureDetail(field);details.push({field,count:facts.length,paintedRows});
  });
  if(opened)await collectCheck(checks,field+'-dismiss',async()=>{
   if(mode==='sheet')await page.getByRole('button',{name:`${label} 접기`,exact:true}).click();
   else {
    const close=page.getByRole('button',{name:'닫기',exact:true});
    if(await close.count())await close.last().click();
    else {
     const collapse=page.getByRole('button',{name:new RegExp(`${label}.*접기`)});
     if(await collapse.count())await collapse.first().click();else throw new Error('DETAIL_DISMISS_MISSING:'+field);
    }
   }
  });
 }
 return {keywords,summaries,details,checks,failures:checks.filter(check=>check.result==='FAILED')};
}
module.exports={scrollGallery,verifyPhoto,verifyText,payload,digest,collectCheck};
