'use strict';
const fs=require('node:fs'),path=require('node:path'),os=require('node:os'),https=require('node:https'),crypto=require('node:crypto');
const {spawn,execFileSync}=require('node:child_process');
const {artifacts}=require('./artifacts.cjs');
const root=path.resolve(__dirname,'../../../../../../..'),native=path.join(root,'frontend/apps/native');
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const git=(...args)=>execFileSync('git',args,{cwd:root,encoding:'utf8'}).trim();
const env={PATH:process.env.PATH,HOME:os.homedir(),TMPDIR:'/private/tmp',LANG:'en_US.UTF-8',LC_ALL:'en_US.UTF-8',EXPO_NO_DOTENV:'1',CI:'1'};
// Build-only origins satisfy the existing Release contract; the isolated entry uses its loopback bootstrap.
const buildEnv={...env,NODE_ENV:'production',PINPOP_NATIVE_BUILD_TARGET:'ios-local-demo',EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:'1',
 EXPO_PUBLIC_PINPOP_API_BASE_URL:'https://api.pinpop.test',EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'pinpop-dev://auth/kakao/callback',EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN:'https://web.pinpop.test',
 PINPOP_IOS_BUNDLE_ID:'com.pinpop.enrichmentverification',PINPOP_IOS_TEAM_ID:'AAAAAAAAAA',PINPOP_ANDROID_PACKAGE:'com.pinpop.enrichmentverification',PINPOP_ANDROID_SHA256_CERT_FINGERPRINT:Array(32).fill('AA').join(':'),
 EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED:'0',EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED:'0',EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED:'0'};
let interrupted=false;const activeChildren=new Set();
function run(command,args,{cwd=root,environment=env,log,timeout=600000,cleanup=false}={}) {
 if(interrupted&&!cleanup)return Promise.reject(new Error("verification interrupted"));
 return new Promise((resolve,reject)=>{
  const fd=log?fs.openSync(log,'w',0o600):null;
  const child=spawn(command,args,{cwd,env:environment,stdio:fd===null?'pipe':['ignore',fd,fd],detached:true});
  activeChildren.add(child);
  const chunks=[];if(fd===null){child.stdout.on('data',b=>chunks.push(b));child.stderr.on('data',b=>chunks.push(b));}
  let timedOut=false;const timer=setTimeout(()=>{timedOut=true;try{process.kill(-child.pid,'SIGTERM');}catch{}},timeout);
  const force=setTimeout(()=>{try{process.kill(-child.pid,'SIGKILL');}catch{}},timeout+10000);
  child.on('error',reject);child.on('close',(code,signal)=>{activeChildren.delete(child);clearTimeout(timer);clearTimeout(force);if(fd!==null)fs.closeSync(fd);
   if(code!==0||signal||timedOut)reject(new Error(command+' failed code='+code+' signal='+signal+' timeout='+timedOut+(log?' log='+log:' '+Buffer.concat(chunks).toString().slice(-2000))));
   else resolve(Buffer.concat(chunks).toString().trim());
  });
 });
}
function sourceHash() {
 const names=git('ls-files','--cached','--others','--exclude-standard','-z','frontend/apps/native','frontend/packages/shared','frontend/packages/design-system','pnpm-lock.yaml','pnpm-workspace.yaml','package.json').split('\0').filter(Boolean).sort();
 return sha(Buffer.concat(names.flatMap(name=>[Buffer.from(name+'\0'),fs.readFileSync(path.join(root,name))])));
}
async function prepare(directory) {
 fs.mkdirSync(directory,{recursive:true,mode:0o700});const checkout=path.join(directory,'checkout'),copy=path.join(checkout,'frontend/apps/native');
 const hash=sourceHash(),receipt=path.join(directory,'prepared.json');
 if(fs.existsSync(receipt)){const old=JSON.parse(fs.readFileSync(receipt));if(old.nativeSourceHash===hash&&fs.existsSync(old.app)&&sha(fs.readFileSync(path.join(old.app,'main.jsbundle')))===old.bundleSha256)return old;}
 fs.mkdirSync(copy,{recursive:true});fs.mkdirSync(path.join(checkout,'frontend/packages'),{recursive:true});
 await run('rsync',['-a','--delete','--exclude','/node_modules','--exclude','/ios','--exclude','/android','--exclude','.env*',native+'/',copy+'/']);
 for(const pkg of ['shared','design-system'])await run('rsync',['-a','--delete','--exclude','.env*',path.join(root,'frontend/packages',pkg)+'/',path.join(checkout,'frontend/packages',pkg)+'/']);
 for(const name of ['package.json','pnpm-workspace.yaml','pnpm-lock.yaml'])fs.copyFileSync(path.join(root,name),path.join(checkout,name));
 if(!fs.existsSync(path.join(checkout,'node_modules')))await run('cp',['-cR',path.join(root,'node_modules'),path.join(checkout,'node_modules')]);
 await run('rsync',['-a',path.join(native,'node_modules')+'/',path.join(copy,'node_modules')+'/']);
 fs.writeFileSync(path.join(copy,'App.tsx'),"import './global.css';\nexport {default} from './src/features/saved-place-card-detail/live-enrichment-preview/device-main';\n");
 const loader=path.join(directory,'register-ts.cjs');fs.writeFileSync(loader,`const fs=require('node:fs');const ts=require(require.resolve('typescript',{paths:[${JSON.stringify(copy)}]}));for(const ext of ['.ts','.tsx'])require.extensions[ext]=(m,f)=>m._compile(ts.transpileModule(fs.readFileSync(f,'utf8'),{fileName:f,compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,esModuleInterop:true,jsx:ts.JsxEmit.ReactJSX}}).outputText,f);`);
 const localEnv={...buildEnv,NODE_OPTIONS:'--require '+loader};
 await run(path.join(copy,'node_modules/.bin/expo'),['prebuild','--no-install','--platform','ios'],{cwd:copy,environment:localEnv,log:path.join(directory,'prebuild.log')});
 const ios=path.join(copy,'ios');const appDelegate=fs.readdirSync(ios).map(name=>path.join(ios,name,'AppDelegate.swift')).find(file=>fs.existsSync(file));
 if(!appDelegate)throw new Error('test checkout AppDelegate missing');
 const delegate=fs.readFileSync(appDelegate,'utf8').split('\nimport Foundation\n')[0].replace('    URLProtocol.registerClass(PinPopVerificationTransport.self)\n','').replace('    PinPopVerificationTransport.install()\n','').replace('    let delegate = ReactNativeDelegate()', '    PinPopVerificationTransport.install()\n    let delegate = ReactNativeDelegate()');
 fs.writeFileSync(appDelegate,delegate+'\n'+fs.readFileSync(path.join(__dirname,'ios-loopback-transport.swift'),'utf8'));
 await run(path.join(copy,'node_modules/.bin/install-skia'),[],{cwd:copy,environment:env,log:path.join(directory,'skia.log')});
 await run('pod',['install'],{cwd:path.join(copy,'ios'),environment:env,log:path.join(directory,'pods.log')});
 const workspace=fs.readdirSync(path.join(copy,'ios')).find(name=>name.endsWith('.xcworkspace'));if(!workspace)throw new Error('iOS workspace missing');
 const scheme=workspace.slice(0,-'.xcworkspace'.length),derived=path.join(directory,'DerivedData');
 await run('xcodebuild',['-workspace',path.join(copy,'ios',workspace),'-scheme',scheme,'-configuration','Release','-sdk','iphonesimulator','-destination','generic/platform=iOS Simulator','-derivedDataPath',derived,'CODE_SIGNING_ALLOWED=NO','ARCHS=arm64','ONLY_ACTIVE_ARCH=YES','build'],{cwd:copy,environment:localEnv,log:path.join(directory,'build.log'),timeout:900000});
 const app=path.join(derived,'Build/Products/Release-iphonesimulator',scheme+'.app');
 const result={nativeSourceHash:hash,sourceSha:git('rev-parse','HEAD'),app,bundleSha256:sha(fs.readFileSync(path.join(app,'main.jsbundle'))),boundary:'Task-only Release entry using production requesters/controllers/full/sheet components'};
 fs.writeFileSync(receipt,JSON.stringify(result,null,2));return result;
}
function expected(key,label,response,photos,requireKeywords=true) {
 const value=response?.enrichment?.graph?response.enrichment:response,graph=value.enrichment??value.graph;
 const labels={MENU:'메뉴',PRICE:'가격',BUSINESS_HOURS:'운영시간',PARKING:'주차'};
 return {key,label,photoIds:photos.map(p=>p.id),keywords:graph?.keywords?.map(k=>k.text)??[],requireKeywords,fields:Object.entries(labels).map(([field,label])=>({field,label,summary:value.fieldSummaries?.[field]?.text,requiresSummary:(graph?.fields?.[field]?.factIds??[]).length>0,
  details:(graph?.fields?.[field]?.factIds??[]).map(id=>{const fact=graph.facts.find(f=>f.id===id),row=value.practicalDetails?.[field]?.find(d=>d.factId===id);return !row?fact.value:'priceText'in row?row.menuName+' - '+row.priceText:'menuName'in row?row.menuName:row.label+': '+row.value;})}))};
}
function fixtureSuites() {
 const p=artifacts('naver-direct-flow'),s=artifacts('shared-enrichment-flow');if(p.manifest.sourceSha!==s.manifest.sourceSha)throw new Error('producer mismatch');
 const base=p.manifest.scenarios['structured-reader'],shared=s.manifest;
 const result=[];
 for(const mode of ['private','shared']) {
  const photos=mode==='private'?p.json('structured-images.json').items[0].images:s.json('ready-detail.json').items[0].images;
  const response=mode==='private'?p.json('structured-detail.json'):s.json('ready-detail.json').items[0];
  const card={key:mode,label:mode==='private'?'개인 정보':'공용 정보',cardId:mode==='private'?base.cardId:shared.cardId,dataEpoch:mode==='private'?base.dataEpoch:shared.dataEpoch,detailCardId:base.cardId,detailEpoch:base.dataEpoch};
  const files=new Map([['/api/v2/saved-place-card-details/'+base.cardId,p.files.get('structured-detail.json')],['/api/v2/saved-place-card-images/query',p.files.get('structured-images.json')],['/api/v2/saved-place-card-enrichment/query',s.files.get('ready-detail.json')]]);
  for(const photo of photos){const bytes=(mode==='private'?p:s).files.get(photo.id+'.webp');if(!bytes)throw new Error('image bytes missing');files.set(new URL(photo.url).pathname,bytes);}
  result.push({name:mode,origin:'https://api.example.test',imageOrigin:'https://images.pinpop.test',cards:[card],mode,files,expected:[expected(mode,card.label,response,photos)],producerSha:p.manifest.sourceSha,inputHashes:{private:p.manifestSha256,shared:s.manifestSha256}});
 }
 return result;
}
async function execute(suite,prepared,output) {
 fs.mkdirSync(output,{recursive:true,mode:0o700});const tls=path.join(output,'tls');fs.mkdirSync(tls);
 const key=path.join(tls,'key.pem'),cert=path.join(tls,'cert.pem');
 await run('openssl',['req','-x509','-newkey','rsa:2048','-nodes','-keyout',key,'-out',cert,'-days','1','-subj','/CN=localhost','-addext','subjectAltName=DNS:localhost,IP:127.0.0.1']);
 const requests=[],token='pp_at_v1.'+crypto.randomBytes(32).toString('base64url'),boot={origin:suite.origin,imageOrigin:suite.imageOrigin??suite.origin,mode:suite.mode,accessToken:token,principalEpoch:1,cards:suite.cards};
 let interruptionCleanup=Promise.resolve(true),stopping=false;
 const stop=()=>{
  if(stopping)return;stopping=true;interrupted=true;
  const groups=[...activeChildren].map(child=>child.pid);
  for(const pid of groups)try{process.kill(-pid,'SIGTERM');}catch{}
  // Children use owned detached groups; terminate those groups even if Node's child exits first.
  interruptionCleanup=new Promise(resolve=>setTimeout(async()=>{
   for(const pid of groups)try{process.kill(-pid,'SIGKILL');}catch{}
   try{const rows=await run('/bin/ps',['-axo','pgid='],{cleanup:true,timeout:3000});resolve(!rows.split(/\s+/).some(group=>groups.includes(Number(group))));}catch{resolve(false);}
  },10000));
 };process.on('SIGTERM',stop);process.on('SIGINT',stop);
 let simulator,servers=[];const report={result:'FAILED',boundary:'Original DB/API bytes replayed to actual iOS Native runtime; replay is not backend authentication proof',sourceSha:git('rev-parse','HEAD'),producerSha:suite.producerSha,nativeSourceHash:prepared.nativeSourceHash,inputHashes:suite.inputHashes,expected:suite.expected,requests};
 try {
  const serve=(req,res)=>{
   const target=new URL(req.url,suite.origin);const body=target.pathname==='/bootstrap'?Buffer.from(JSON.stringify(boot)):suite.files.get(target.pathname);
   if(target.pathname.startsWith('/api/')&&req.headers.authorization!=='Bearer '+token){res.writeHead(401);res.end();return;}
   if(body){requests.push({path:target.pathname,sha256:sha(body),bytes:body.length});res.writeHead(200,{'Content-Type':target.pathname.endsWith('.webp')||target.pathname.includes('/enrichment/images/')?'image/webp':'application/json','Cache-Control':'no-store'});res.end(body);}
   else{requests.push({path:target.pathname,status:404});res.writeHead(404);res.end();}
  };
  for(const port of [19127]) {
   const server=https.createServer({key:fs.readFileSync(key),cert:fs.readFileSync(cert)},serve);
   await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(port,'127.0.0.1',resolve);});servers.push(server);
  }
  const runtimes=JSON.parse(await run('xcrun',['simctl','list','runtimes','--json'])).runtimes.filter(r=>r.isAvailable&&r.platform==='iOS'&&r.version.startsWith('26.')).sort((a,b)=>b.version.localeCompare(a.version,undefined,{numeric:true}));
  // Current Expo app uses AppDelegate lifecycle; iOS 27 requires a separate scene migration.
  const runtime=runtimes[0],type=runtime?.supportedDeviceTypes?.find(t=>t.productFamily==='iPhone');if(!type)throw new Error('iOS 26 verification runtime unavailable');
  simulator=await run('xcrun',['simctl','create','PinPop Enrichment '+crypto.randomUUID(),type.identifier,runtime.identifier]);report.simulator=simulator;report.runtime=runtime.identifier;
  fs.writeFileSync(path.join(output,'owned-simulator.json'),JSON.stringify({simulator}),{flag:'wx',mode:0o600});
  await run('xcrun',['simctl','boot',simulator]);await run('xcrun',['simctl','bootstatus',simulator,'-b']);
  await run('xcrun',['simctl','keychain',simulator,'add-root-cert',cert]);
  await run('xcrun',['simctl','install',simulator,prepared.app]);
  const host=path.join(output,'UITests');await run('rsync',['-a',path.join(native,'ios-uitests/ShareHost')+'/',host+'/']);
  fs.writeFileSync(path.join(host,'ShareHostUITests/ShareHostUITests.swift'),fs.readFileSync(path.join(__dirname,'ios-ui-test.swift'),'utf8').replace('__EXPECTED_BASE64__',Buffer.from(JSON.stringify(suite.expected)).toString('base64')));
  const result=path.join(output,'ui.xcresult');
  try {await run('xcodebuild',['-project',path.join(host,'PinPopShareHost.xcodeproj'),'-scheme','PinPopShareHost','-configuration','Release','-destination','platform=iOS Simulator,id='+simulator,'-derivedDataPath',path.join(output,'TestDerivedData'),'-resultBundlePath',result,'CODE_SIGNING_ALLOWED=NO','ARCHS=arm64','ONLY_ACTIVE_ARCH=YES','-parallel-testing-enabled','NO','test'],{cwd:host,log:path.join(output,'ui.log'),timeout:360000});report.result='PASS';}
  catch(error){report.result='FAILED';report.error=error.message;}
  if(fs.existsSync(result))await run('xcrun',['xcresulttool','export','attachments','--path',result,'--output-path',path.join(output,'screenshots')],{log:path.join(output,'export.log')});
 } catch(error){report.result='FAILED';report.error=error.message;}
 finally {
  let cleanup=await interruptionCleanup;
  for(const server of servers){server.closeAllConnections();await new Promise(resolve=>server.close(resolve));}
  if(simulator){for(const action of ['shutdown','delete'])try{await run('xcrun',['simctl',action,simulator],{cleanup:true,timeout:10000});}catch{cleanup=false;}}
  process.removeListener('SIGTERM',stop);process.removeListener('SIGINT',stop);
  fs.rmSync(tls,{recursive:true,force:true});report.cleanup=cleanup?'PASS':'FAILED';if(!cleanup)report.result='FAILED';
  fs.writeFileSync(path.join(output,'native-ios.json'),JSON.stringify(report,null,2));
 }
 return report;
}
async function main() {
 if(process.platform!=='darwin')throw new Error('Actual iOS verification requires macOS');
 const args=process.argv.slice(2),directory=process.env.PINPOP_ENRICHMENT_IOS_BUILD_DIR??path.join('/private/tmp','pinpop-enrichment-ios-build');
 if(args.length&&args[0]!=='--prepare')throw new Error('Supported invocation: no args or --prepare');
 const prepared=await prepare(directory);if(args[0]==='--prepare'){console.log('Prepared iOS runtime: '+path.join(directory,'prepared.json'));return;}
 const output=path.join(root,'backend/build/native-ios-preview',crypto.randomUUID());const reports=[];
 for(const suite of fixtureSuites()){if(interrupted)break;reports.push(await execute(suite,prepared,path.join(output,suite.name)));}
 fs.writeFileSync(path.join(output,'result.json'),JSON.stringify({result:reports.every(r=>r.result==='PASS')?'PASS':'FAILED',providerCalls:0,reports},null,2));
 console.log('Actual iOS evidence: '+output);if(reports.some(r=>r.result!=='PASS'))process.exitCode=1;
}
module.exports={prepare,execute,expected,fixtureSuites};
if(require.main===module)main().catch(error=>{console.error(error.message);process.exitCode=1;});
