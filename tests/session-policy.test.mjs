import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const code=readFileSync(new URL('../web/session-policy.js',import.meta.url),'utf8');
const {PlaybackPolicy,playableModes,isCard,cameraCandidates,ResolutionPlan,viewingPlan,zoomBounds,clampZoom,clampPan,livePlaybackRate,shouldPlay,frameDelta,needsRenewal,nextRenewal,canRestoreConnection,renewalPass,PlaybackEpoch,bootstrapHints,reusablePlayback,shouldObserveQuality,warmHandoffBudgetMs,benchmarkProfiles,benchmarkOutcome,mediaErrorCategory,nativeHandoffAllowed,mseBufferAttached,nativeBenchmarkResult,benchmarkSampleMs,energyDelta,handoffFrameReady,benchmarkCancelReason,watchdogFailure,startupWatchdogMs,stallWatchdogMs,settleBudgetMs,LocalRecovery,diagnosticSlot,runtimeHandoffPair,RuntimeHandoffGate,selectedRetentionMs,peerRetentionMs,retentionAllowed,retentionRemaining,MsePendingQueue,mseTrimPoint,stableLiveRate,bufferedAheadMs,StartupFrames}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));
test('transport fallback and retry budget are camera-local',()=>{
  const a=new PlaybackPolicy(['mse','webrtc']), b=new PlaybackPolicy(['mse','webrtc']);
  assert.equal(a.mode,'mse');assert.equal(a.fail(0),1000);assert.equal(a.mode,'webrtc');
  assert.equal(b.mode,'mse');assert.equal(b.failures,0);
  for(let i=0;i<4;i++)assert.notEqual(a.fail(0),null);
  assert.equal(a.fail(0),null);b.stable();assert.equal(b.fail(1),1500);
  a.reset();assert.equal(a.mode,'mse');
});
test('only supported modes and registered card names are accepted',()=>{
  assert.deepEqual(playableModes({RTCPeerConnection:true}),['webrtc']);
  assert.deepEqual(playableModes({}),[]);
  const id='0123456789abcdef0123456789abcdef';
  const card={id,name:'Camera',ready:true,hd:'hc_'+id+'_hd',sd:'hc_'+id+'_sd'};
  assert.equal(isCard(card),true);
  assert.equal(isCard({...card,hd:'xiaomi://bad'}),false);
  assert.equal(isCard({...card,sd:'hc_'+id+'_hd'}),false);
  assert.equal(isCard({...card,hd:'homecam_hd',sd:'homecam_sd'}),true);
});

test('quality probing selects the highest decoded resolution and restores best candidate',()=>{
  const p=new ResolutionPlan(['3','hd','auto','sd'],['mse','webrtc']);
  assert.equal(p.source,'3');assert.equal(p.failure(),'next');assert.equal(p.mode,'webrtc');
  assert.equal(p.observe(640,360),'next');assert.equal(p.source,'hd');
  assert.equal(p.observe(1920,1080),'next');assert.equal(p.source,'auto');
  assert.equal(p.observe(1280,720),'next');assert.equal(p.source,'sd');
  assert.equal(p.observe(640,360),'best');assert.equal(p.source,'hd');assert.equal(p.mode,'mse');assert.equal(p.locked,true);
});
test('full resolution ends probing, malformed and unrelated sources excluded',()=>{
  const id='0123456789abcdef0123456789abcdef', hd='hc_'+id+'_hd',sd='hc_'+id+'_sd',q3='hc_'+id+'_q3';
  assert.deepEqual(cameraCandidates({id,hd,sd,candidates:['bad',q3,q3,hd]}),[q3,hd,sd]);
  const p=new ResolutionPlan([q3,hd,sd],['mse','webrtc']);
  assert.equal(p.observe(0,0),'stay');assert.equal(p.locked,false);
  assert.equal(p.observe(2304,1296),'stay');assert.equal(p.locked,true);assert.equal(p.source,q3);
});
test('all candidates fail with finite attempts; plans independent',()=>{
  const a=new ResolutionPlan(['3','hd'],['mse','webrtc']),b=new ResolutionPlan(['3','hd'],['mse','webrtc']);
  for(let i=0;i<3;i++)assert.equal(a.failure(),'next');
  assert.equal(a.failure(),'failed');assert.equal(a.source,undefined);assert.equal(b.source,'3');
});

test('confirmed high profile later fails, lower candidates remain available',()=>{
  const p=new ResolutionPlan(['3','hd','sd'],['mse','webrtc']);
  assert.equal(p.observe(2304,1296),'stay');assert.equal(p.locked,true);
  assert.equal(p.rejectSelected(),'next');assert.equal(p.source,'hd');
  assert.equal(p.observe(1920,1080),'next');assert.equal(p.observe(640,360),'best');
  assert.equal(p.source,'hd');assert.equal(p.rejectSelected(),'next');assert.equal(p.source,'sd');
  assert.equal(p.observe(640,360),'stay');assert.equal(p.rejectSelected(),'failed');
});

test('home prefers SD, fullscreen prefers 2K, with independent fallback',()=>{
  const id='0123456789abcdef0123456789abcdef',hd='hc_'+id+'_hd',sd='hc_'+id+'_sd',q3='hc_'+id+'_q3';
  const card={id,hd,sd,candidates:[q3,hd,sd]};
  const home=viewingPlan(card,['mse','webrtc']),full=viewingPlan(card,['mse','webrtc'],true);
  assert.equal(home.source,sd);assert.equal(full.source,q3);
  assert.equal(home.observe(640,360),'stay');assert.equal(home.locked,true);
  assert.equal(full.observe(2304,1296),'stay');assert.equal(full.locked,true);
  assert.equal(full.rejectSelected(),'next');assert.equal(full.source,hd);assert.equal(home.source,sd);
  const fallback=viewingPlan(card,['mse']);
  assert.equal(fallback.failure(),'next');assert.equal(fallback.source,q3);
  assert.equal(fallback.observe(2304,1296),'stay');
  assert.equal(viewingPlan({...card,sd:''},['mse']).source,q3);
});

test('fullscreen fit/fill and zoom preserve aspect and constrain panning',()=>{
    assert.deepEqual(zoomBounds(1600,720,2304,1296,1,false),{x:0,y:0});
    const fill=zoomBounds(1600,720,2304,1296,1,true);
    assert.equal(fill.x,0);assert.equal(fill.y,90);
    assert.deepEqual(zoomBounds(1600,720,2304,1296,2,false),{x:480,y:360});
    assert.equal(clampZoom(7),5);assert.equal(clampZoom(.1),1);
    assert.equal(clampPan(-800,480),-480);assert.equal(clampPan(200,0),0);
    assert.deepEqual(zoomBounds(0,720,2304,1296,2),{x:0,y:0});
});

test('only visible feeds decode; navigation and background suspend them',()=>{
    assert.equal(shouldPlay(true,false,'home',null,'a'),true);
    assert.equal(shouldPlay(true,false,'home','a','b'),false);
    assert.equal(shouldPlay(true,false,'home','a','a'),true);
    assert.equal(shouldPlay(true,false,'settings',null,'a'),false);
    assert.equal(shouldPlay(true,true,'home',null,'a'),false);
});
test('bounded adaptive latency and interval frame counters',()=>{
    assert.equal(livePlaybackRate(.65),1);
    assert.equal(livePlaybackRate(1,true),1);
    assert.ok(livePlaybackRate(1)>1);
    assert.ok(livePlaybackRate(.1)<1);
    assert.equal(livePlaybackRate(20),2);
    assert.deepEqual(frameDelta(300,80,100,10,10000),{frames:200,dropped:70,fps:13});
});

test('persisted hints cannot bypass SD or select unknown streams',()=>{
    const id='0123456789abcdef0123456789abcdef',hd='hc_'+id+'_hd',sd='hc_'+id+'_sd',q3='hc_'+id+'_q3';
    const card={id,hd,sd,candidates:[q3,hd,sd]};
    assert.equal(viewingPlan(card,['mse','webrtc'],true,{source:hd,mode:'webrtc',pixels:2304*1296}).mode,'webrtc');
    assert.equal(viewingPlan(card,['mse','webrtc'],false,{source:q3,mode:'webrtc',pixels:2304*1296}).source,sd);
    assert.equal(viewingPlan(card,['mse'],true,{source:'other',mode:'mse',pixels:2304*1296}).source,q3);
});

test('automatic credential requests are independent, finite and never triggered by local transport failures',()=>{
    const a={id:'a',ready:false,sessionState:'auth-unknown'},b={id:'b',ready:false,sessionState:'missing'},c={id:'c',ready:false,sessionState:'unreachable'};
    const attempted=new Set();
    assert.equal(nextRenewal([a,b,c],attempted),a);
    attempted.add(a.id);
    assert.equal(nextRenewal([a,b,c],attempted),b);
    attempted.add(b.id);
    assert.equal(nextRenewal([a,b,c],attempted),undefined);
    assert.equal(needsRenewal({...a,ready:true}),false);
    assert.equal(needsRenewal(c),false);
    assert.equal(needsRenewal({...c,sessionState:'rejected'}),true);
});

test('bootstrap hints are scoped per camera and never need a per-player bridge read',()=>{
    const a='0123456789abcdef0123456789abcdef',b='1123456789abcdef0123456789abcdef';
    const hint={source:'hc_'+a+'_sd',mode:'mse',pixels:640*360};
    assert.deepEqual(bootstrapHints({[a+':home']:hint},a),[hint,null]);
    assert.deepEqual(bootstrapHints({[a+':home']:hint},b),[null,null]);
    assert.deepEqual(bootstrapHints({},'invalid'),[null,null]);
});
test('stopping or changing playback invalidates old asynchronous completion',()=>{
    const a=new PlaybackEpoch(),b=new PlaybackEpoch();
    const old=a.token(),other=b.token();
    a.invalidate();
    assert.equal(a.current(old),false);
    assert.equal(b.current(other),true);
    const newer=a.token();
    assert.equal(a.current(newer),true);
    a.invalidate();
    assert.equal(a.current(newer),false);
});

test('only fresh matching source and transport can reuse an existing decoder',()=>{
    const plan=new ResolutionPlan(['sd'],['mse']);
    assert.equal(reusablePlayback(plan,'sd','mse',true,100),true);
    assert.equal(reusablePlayback(plan,'hd','mse',true,100),false);
    assert.equal(reusablePlayback(plan,'sd','webrtc',true,100),false);
    assert.equal(reusablePlayback(plan,'sd','mse',false,100),false);
    assert.equal(reusablePlayback(plan,'sd','mse',true,1501),false);
    assert.equal(reusablePlayback(plan,'sd','mse',true,NaN),false);
});
test('target resolution locks on first frame, lower fullscreen profiles stabilize',()=>{
    const p=new ResolutionPlan(['q3','sd'],['mse']);
    assert.equal(shouldObserveQuality(p,2304,1296,0,true),true);
    assert.equal(shouldObserveQuality(p,640,360,1999,true),false);
    assert.equal(shouldObserveQuality(p,640,360,2000,true),true);
    assert.equal(shouldObserveQuality(p,0,0,2000,true),false);
    assert.equal(p.observe(2304,1296),'stay');
    assert.equal(shouldObserveQuality(p,2304,1296,3000,true),false);
    assert.equal(shouldObserveQuality(new ResolutionPlan(['sd'],['mse'],1),640,360,0,false),true);
    assert.equal(warmHandoffBudgetMs,250);
});

test('benchmark selects only ready registered distinct profiles and classifies measured resolution',()=>{
    const id='0123456789abcdef0123456789abcdef',hd='hc_'+id+'_hd',sd='hc_'+id+'_sd',q3='hc_'+id+'_q3';
    const card={id,hd,sd,ready:true,candidates:[q3,hd,sd]};
    assert.deepEqual(benchmarkProfiles(card),[sd,q3]);
    assert.deepEqual(benchmarkProfiles({...card,ready:false}),[]);
    assert.deepEqual(benchmarkProfiles({...card,sessionState:'checking'}),[]);
    assert.equal(benchmarkOutcome('high',2304,1296,50,false,false),'pass');
    assert.equal(benchmarkOutcome('high',640,360,50,false,false),'resolution');
    assert.equal(benchmarkOutcome('sd',640,360,50,true,false),'failed');
    assert.equal(benchmarkOutcome('sd',640,360,0,false,false),'failed');
});

test('slow startup has its own budget; established video stall still uses 12s',()=>{
  assert.equal(watchdogFailure(null,0,20096),null);
  assert.equal(watchdogFailure(null,0,startupWatchdogMs-1),null);
  assert.equal(watchdogFailure(null,0,startupWatchdogMs),'startup-timeout');
  assert.equal(watchdogFailure(20000,20000,20000+stallWatchdogMs),'stall-timeout');
  assert.equal(watchdogFailure(0,20000,20000+stallWatchdogMs-1),null);
  assert.equal(watchdogFailure(null,100,99),null);
  assert.equal(settleBudgetMs,25000);
});
test('local recovery has a finite independent budget, reset only explicitly',()=>{
  const a=new LocalRecovery(),b=new LocalRecovery();
  assert.deepEqual([a.next(),a.next(),a.next(),a.next(),a.next()],[5000,15000,30000,null,null]);
  assert.equal(b.next(),5000);a.reset();assert.equal(a.next(),5000);
});

test('diagnostic labels use engine slots, never infer a dashboard ordinal',()=>{
  assert.equal(diagnosticSlot({diagnosticSlot:7}),7);
  for(const n of [undefined,null,-1,0,10000,1.5,'2'])assert.equal(diagnosticSlot({diagnosticSlot:n}),0);
  assert.equal(diagnosticSlot(null),0);
});

test('targeted restore is available only for known credential recovery states',()=>{
    const id='0123456789abcdef0123456789abcdef';
    const card={id,name:'Camera',hd:'hc_'+id+'_hd',sd:'hc_'+id+'_sd',ready:false};
    for(const state of ['missing','expired','rejected','auth-unknown'])assert.equal(canRestoreConnection({...card,sessionState:state}),true);
    for(const state of ['unreachable','checking','ready','transport','media-probe',undefined])assert.equal(canRestoreConnection({...card,sessionState:state}),false);
    assert.equal(canRestoreConnection({...card,ready:true,sessionState:'auth-unknown'}),false);
    assert.equal(canRestoreConnection({...card,hd:'unregistered',sessionState:'auth-unknown'}),false);
});
test('explicit sync can recover a camera skipped by the automatic pass but visits it only once',()=>{
    const card={id:'one',ready:false,sessionState:'auth-unknown'};
    const tried=new Set(['one']);
    assert.equal(nextRenewal([card],renewalPass(true,tried)),undefined);
    const manual=renewalPass(false,tried);
    assert.equal(nextRenewal([card],manual),card);
    manual.add(card.id);
    assert.equal(nextRenewal([card],manual),undefined);
    assert.deepEqual([...tried],['one']);
});

test('media errors are mapped only from standard numeric codes',()=>{
  assert.deepEqual([1,2,3,4,0,undefined,'3',{},'privateToken'].map(mediaErrorCategory),['aborted','network','decode','unsupported','unknown','unknown','unknown','unknown','unknown']);
});

test('native handoff refuses stale, hidden and cancelled requests',()=>{
  const valid=[true,false,'home',true,true,true];assert.equal(nativeHandoffAllowed(...valid),true);
  for(let i=0;i<valid.length;i++){const a=valid.slice();a[i]=i===2?'settings':!a[i];assert.equal(nativeHandoffAllowed(...a),false);}
});

test('MSE late buffer callbacks ignore disposed, closed and removed buffers',()=>{
    const sb={},ms={readyState:'open',sourceBuffers:[sb]};
    assert.equal(mseBufferAttached(false,ms,sb),true);
    assert.equal(mseBufferAttached(true,ms,sb),false);
    assert.equal(mseBufferAttached(false,{...ms,readyState:'closed'},sb),false);
    assert.equal(mseBufferAttached(false,{...ms,sourceBuffers:[]},sb),false);
    assert.equal(mseBufferAttached(false,null,sb),false);
});

test('native benchmark accepts only fixed results from a successful local reply',()=>{
    for(const value of ['pass','failed','resolution','error','timeout','cancelled'])assert.equal(nativeBenchmarkResult(200,value),value);
    for(const value of ['sampled','closed','privateToken',null,{},'pass\nsecret'])assert.equal(nativeBenchmarkResult(200,value),'unavailable');
    assert.equal(nativeBenchmarkResult(409,'pass'),'unavailable');
});

test('extended sampling is limited to standalone 2K and native',()=>{
    for(const phase of ['idle','sd','overlap','high','native'])assert.equal(benchmarkSampleMs(false,phase),4000);
    assert.equal(benchmarkSampleMs(true,'high'),20000);assert.equal(benchmarkSampleMs(true,'native'),20000);
    assert.equal(benchmarkSampleMs(true,'overlap'),4000);assert.equal(benchmarkSampleMs('true','native'),4000);
});
test('CPU and thermal deltas use fixed bounded metrics',()=>{
    assert.deepEqual(energyDelta({hostCpuMs:100,thermal:1},{hostCpuMs:400,thermal:2}),{cpu:300,before:1,after:2});
    assert.deepEqual(energyDelta({hostCpuMs:400,thermal:9},{hostCpuMs:100,thermal:'1'}),{cpu:-1,before:-1,after:-1});
    assert.deepEqual(energyDelta(null,null),{cpu:-1,before:-1,after:-1});
});

test('handoff requires fresh exact decoded dimensions and actual frame callbacks',()=>{
    assert.equal(handoffFrameReady('sd',640,360,100,false,true),true);
    assert.equal(handoffFrameReady('high',2304,1296,1000,false,true),true);
    for(const args of [['sd',640,360,1001,false,true],['high',640,360,100,false,true],['sd',640,360,-1,false,true],['sd',640,360,100,true,true],['sd',640,360,100,false,false]])assert.equal(handoffFrameReady(...args),false);
});
test('benchmark cancellation reason is bounded',()=>{
    assert.equal(benchmarkCancelReason('deadline'),'deadline');assert.equal(benchmarkCancelReason('background'),'background');assert.equal(benchmarkCancelReason('privateToken'),'unknown');
});

test('runtime overlap admits only a ready registered SD/q3 MSE pair with fresh exact frames',()=>{
    const id='a'.repeat(32),sd='hc_'+id+'_sd',high='hc_'+id+'_q3',hd='hc_'+id+'_hd';
    const card={id,name:'test',hd,sd,ready:true,candidates:[high,hd,sd]};
    assert.equal(runtimeHandoffPair(card,sd,high,'mse','mse',640,360,100,true),true);
    assert.equal(runtimeHandoffPair(card,high,sd,'mse','mse',2304,1296,100,true),true);
    for(const args of [[{...card,ready:false},sd,high,'mse','mse',640,360,100,true],[card,sd,hd,'mse','mse',640,360,100,true],[card,sd,high,'webrtc','mse',640,360,100,true],[card,sd,high,'mse','mse',640,360,1001,true],[card,high,sd,'mse','mse',640,360,100,true],[card,sd,high,'mse','mse',640,360,100,false]])assert.equal(runtimeHandoffPair(...args),false);
});
test('global overlap lease, independent camera/direction cooldowns and unknown cleanup fail closed',()=>{
    const gate=new RuntimeHandoffGate(),a=gate.acquire(0,'a:up');
    assert.ok(a);assert.equal(gate.reason(100,'b:up'),'busy');assert.equal(gate.acquire(100,'b:up'),null);
    assert.equal(gate.finish({},100,true,true),false);
    assert.equal(gate.finish(a,100,true,true),true);
    assert.equal(gate.reason(100,'a:up'),'cooldown');
    const b=gate.acquire(100,'b:up');assert.ok(b);
    assert.equal(gate.finish(a,101,false,false),false);
    assert.equal(gate.finish(b,200,false,true),true);
    assert.equal(gate.reason(201,'b:up'),'cooldown');
    const reverse=gate.acquire(201,'a:down');assert.ok(reverse);
    assert.equal(gate.finish(reverse,202,true,true),true);
    assert.equal(gate.acquire(10099,'a:up'),null);
    const again=gate.acquire(10100,'a:up');assert.ok(again);
    assert.equal(gate.finish(again,10101,true,false),true);
    assert.equal(gate.reason(999999,'c:up'),'disabled');
});
test('SD retention bounded to exact fresh MSE frames, at most two cameras and absolute caps',()=>{
    assert.equal(selectedRetentionMs,5000);assert.equal(peerRetentionMs,10000);
    const valid=[2,true,true,'sd','sd','mse',640,360,100,true];
    assert.equal(retentionAllowed(...valid),true);
    for(const [i,x] of [[0,3],[1,false],[2,false],[3,'other'],[5,'webrtc'],[6,2304],[8,1001],[9,false]]){
        const a=valid.slice();a[i]=x;assert.equal(retentionAllowed(...a),false);
    }
    assert.equal(retentionRemaining(5000,2000),3000);assert.equal(retentionRemaining(5000,5001),0);
    assert.equal(retentionRemaining(100000,0),10000);assert.equal(retentionRemaining(NaN,0),0);
});

test('MSE pending queue is lazy, bounded, ordered and uses a single pending message directly',()=>{
    const q=new MsePendingQueue(),a=Uint8Array.of(1,2).buffer,b=Uint8Array.of(3,4).buffer;
    assert.equal(q.bytes,0);assert.equal(q.take(),null);assert.equal(q.push(a),true);assert.equal(q.take(),a);
    assert.equal(q.push(a),true);assert.equal(q.push(b),true);assert.deepEqual([...q.take()],[1,2,3,4]);
    assert.equal(q.peak,4);assert.equal(q.bytes,0);
    const cap=new ArrayBuffer(2097152);assert.equal(q.push(cap),true);assert.equal(q.push(a),false);assert.equal(q.take(),cap);
    for(let i=0;i<256;i++)assert.equal(q.push(a),true);
    assert.equal(q.push(b),false);q.clear();assert.equal(q.take(),null);
    assert.equal(q.push(new ArrayBuffer(0)),false);assert.equal(q.push('privateToken'),false);
});
test('MSE history removal batches half-second increments; rate smoothing preserves target',()=>{
    assert.equal(mseTrimPoint(0,5.1),null);assert.equal(mseTrimPoint(0,5.5),0.5);
    assert.equal(mseTrimPoint(2,7.4),null);assert.equal(mseTrimPoint(2,8),3);
    assert.equal(stableLiveRate(.65,false,1),1);assert.equal(stableLiveRate(.70,false,1.05),1);
    assert.equal(stableLiveRate(1,true,1),1);assert.equal(stableLiveRate(20,false,1),2);
    const ranges={length:2,start:i=>[0,5][i],end:i=>[2,7][i]};
    assert.equal(bufferedAheadMs(ranges,6.5),500);assert.equal(bufferedAheadMs(ranges,3),-1);
    assert.equal(bufferedAheadMs(null,1),-1);
});


test('startup cohort counts unique initial camera objects only, at most first and all',()=>{
  const a={},b={},c={},d={},p=new StartupFrames();p.begin([a,b,c]);
  assert.equal(p.observe(d),null);
  assert.deepEqual(p.observe(a),{ready:1,total:3});
  assert.equal(p.observe(a),null);assert.equal(p.observe(b),null);
  assert.deepEqual(p.observe(c),{ready:3,total:3});
  assert.equal(p.observe(c),null);p.begin([d]);assert.equal(p.observe(d),null);
});
test('startup cohort cancellation and single/empty registry are bounded',()=>{
  const a={},b={},p=new StartupFrames();p.begin([a,b]);p.cancel();
  assert.equal(p.observe(a),null);p.begin([a]);assert.equal(p.observe(a),null);
  const one=new StartupFrames();one.begin([a]);assert.deepEqual(one.observe(a),{ready:1,total:1});
  const empty=new StartupFrames();empty.begin([]);assert.equal(empty.observe(a),null);
  const cancelled=new StartupFrames();cancelled.cancel();cancelled.begin([a]);assert.equal(cancelled.observe(a),null);
});
