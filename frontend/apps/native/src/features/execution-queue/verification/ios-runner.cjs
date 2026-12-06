'use strict';
const fs=require('node:fs'),path=require('node:path'),os=require('node:os'),crypto=require('node:crypto');
const {spawn,execFileSync}=require('node:child_process');
const root=path.resolve(__dirname,'../../../../../../..'),native=path.join(root,'frontend/apps/native');
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const git=(...args)=>execFileSync('git',args,{cwd:root,encoding:'utf8'}).trim();
const env={PATH:process.env.PATH,HOME:os.homedir(),TMPDIR:'/private/tmp',LANG:'en_US.UTF-8',LC_ALL:'en_US.UTF-8',EXPO_NO_DOTENV:'1',CI:'1'};
// Build-only origins satisfy the existing Release contract; the isolated entry uses synthetic in-process transport.
const buildEnv={...env,NODE_ENV:'production',PINPOP_NATIVE_BUILD_TARGET:'ios-local-demo',EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO:'1',
 EXPO_PUBLIC_PINPOP_API_BASE_URL:'https://api.pinpop.test',EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI:'pinpop-dev://auth/kakao/callback',EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN:'https://web.pinpop.test',
 PINPOP_IOS_BUNDLE_ID:'com.pinpop.scheduleverification',PINPOP_IOS_TEAM_ID:'AAAAAAAAAA',PINPOP_ANDROID_PACKAGE:'com.pinpop.scheduleverification',PINPOP_ANDROID_SHA256_CERT_FINGERPRINT:Array(32).fill('AA').join(':'),
 EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED:'0',EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED:'0',EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED:'0'};
let interrupted=false;const activeChildren=new Set();
for(const signal of ['SIGINT','SIGTERM'])process.once(signal,()=>{interrupted=true;for(const child of activeChildren)try{process.kill(-child.pid,'SIGTERM');}catch{}});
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
 fs.writeFileSync(path.join(copy,'App.tsx'),"import './global.css';\nexport {default} from './src/features/execution-queue/verification/device-main';\n");
 const loader=path.join(directory,'register-ts.cjs');fs.writeFileSync(loader,`const fs=require('node:fs');const ts=require(require.resolve('typescript',{paths:[${JSON.stringify(copy)}]}));for(const ext of ['.ts','.tsx'])require.extensions[ext]=(m,f)=>m._compile(ts.transpileModule(fs.readFileSync(f,'utf8'),{fileName:f,compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,esModuleInterop:true,jsx:ts.JsxEmit.ReactJSX}}).outputText,f);`);
 const localEnv={...buildEnv,NODE_OPTIONS:'--require '+loader};
 await run(path.join(copy,'node_modules/.bin/expo'),['prebuild','--no-install','--platform','ios'],{cwd:copy,environment:localEnv,log:path.join(directory,'prebuild.log')});
 const ios=path.join(copy,'ios');
 await run('pod',['install'],{cwd:path.join(copy,'ios'),environment:env,log:path.join(directory,'pods.log')});
 const workspace=fs.readdirSync(path.join(copy,'ios')).find(name=>name.endsWith('.xcworkspace'));if(!workspace)throw new Error('iOS workspace missing');
 const scheme=workspace.slice(0,-'.xcworkspace'.length),derived=path.join(directory,'DerivedData');
 await run('xcodebuild',['-workspace',path.join(copy,'ios',workspace),'-scheme',scheme,'-configuration','Release','-sdk','iphonesimulator','-destination','generic/platform=iOS Simulator','-derivedDataPath',derived,'CODE_SIGNING_ALLOWED=NO','ARCHS=arm64','ONLY_ACTIVE_ARCH=YES','build'],{cwd:copy,environment:localEnv,log:path.join(directory,'build.log'),timeout:900000});
 const app=path.join(derived,'Build/Products/Release-iphonesimulator',scheme+'.app');
 const result={nativeSourceHash:hash,sourceSha:git('rev-parse','HEAD'),app,bundleSha256:sha(fs.readFileSync(path.join(app,'main.jsbundle'))),boundary:'Task-only Release entry, production Native course/detail/stack/sheet controllers and requesters, synthetic in-process transport; no actual provider or user session'};
 fs.writeFileSync(receipt,JSON.stringify(result,null,2));return result;
}

module.exports={prepare,run,sourceHash};
if(require.main===module)prepare('/private/tmp/pinpop-schedule-ui-runtime').then(value=>console.log(JSON.stringify(value))).catch(error=>{console.error(error.message);process.exitCode=1});
