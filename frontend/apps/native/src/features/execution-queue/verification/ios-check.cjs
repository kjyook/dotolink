'use strict';
const fs = require('node:fs'), path = require('node:path'), crypto = require('node:crypto');
const {prepare, run, sourceHash} = require('./ios-runner.cjs');
async function main() {
 const mode = process.argv[2] ?? 'regular'; if (!['regular','small','large'].includes(mode)) throw new Error('Expected regular, small or large');
 const prepared = await prepare('/private/tmp/pinpop-schedule-ui-runtime');
 const root = path.resolve(__dirname,'../../../../../../..');
 const output = path.join('/private/tmp/pinpop-schedule-ui-evidence',mode+'-'+Date.now()); fs.mkdirSync(output,{recursive:true});
 const runtimes = JSON.parse(await run('xcrun',['simctl','list','runtimes','--json'])).runtimes;
 const runtime = runtimes.find(r => r.isAvailable && r.identifier.endsWith('iOS-26-5')); if(!runtime)throw new Error('iOS 26.5 unavailable');
 const deviceType = mode === 'small' ? 'com.apple.CoreSimulator.SimDeviceType.iPhone-SE-3rd-generation' : 'com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro';
 let simulator; const report = {result:'FAILED',mode,prepared,providerCalls:0,output};
 try {
  simulator = await run('xcrun',['simctl','create','PinPop Schedule '+mode+' '+crypto.randomUUID(),deviceType,runtime.identifier]); report.simulator=simulator;
  fs.writeFileSync(path.join(output,'owned-simulator.json'),JSON.stringify({simulator}));
  await run('xcrun',['simctl','boot',simulator]); await run('xcrun',['simctl','bootstatus',simulator,'-b']);
  if(mode==='large'){
   await run('xcrun',['simctl','ui',simulator,'content_size','accessibility-extra-large']);
   await run('xcrun',['simctl','spawn',simulator,'defaults','write','com.apple.Accessibility','ReduceMotionEnabled','-bool','YES']);
  }
  await run('xcrun',['simctl','install',simulator,prepared.app]);
  const host=path.join(output,'UITests'); await run('rsync',['-a',path.join(root,'frontend/apps/native/ios-uitests/ShareHost')+'/',host+'/']);
  fs.copyFileSync(path.join(__dirname,'ios-ui-test.swift'),path.join(host,'ShareHostUITests/ShareHostUITests.swift'));
  const result=path.join(output,'ui.xcresult');
  try { await run('xcodebuild',['-project',path.join(host,'PinPopShareHost.xcodeproj'),'-scheme','PinPopShareHost','-configuration','Release','-destination','platform=iOS Simulator,id='+simulator,'-derivedDataPath',path.join('/private/tmp/pinpop-schedule-ui-runtime','TestDerivedData'),'-resultBundlePath',result,'CODE_SIGNING_ALLOWED=NO','ARCHS=arm64','ONLY_ACTIVE_ARCH=YES','-parallel-testing-enabled','NO','test'],{cwd:host,log:path.join(output,'ui.log'),timeout:480000}); report.result='PASS'; }
  catch(error){report.error=error.message;}
  if(fs.existsSync(result))await run('xcrun',['xcresulttool','export','attachments','--path',result,'--output-path',path.join(output,'screenshots')],{log:path.join(output,'export.log')});
  if(prepared.nativeSourceHash!==sourceHash()){report.result='FAILED';report.error='Source changed during iOS validation';}
 } catch(error){report.error=error.message;}
 finally {
  report.cleanup='PASS';if(simulator)for(const action of ['shutdown','delete'])try{await run('xcrun',['simctl',action,simulator],{cleanup:true,timeout:10000});}catch{report.cleanup='FAILED';report.result='FAILED';}
  fs.writeFileSync(path.join(output,'result.json'),JSON.stringify(report,null,2)); console.log(JSON.stringify(report));
 }
 if(report.result!=='PASS')process.exitCode=1;
}
main().catch(error=>{console.error(error.message);process.exitCode=1;});
