import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const code=readFileSync(new URL('../web/session-policy.js',import.meta.url),'utf8');
const {PlaybackPolicy,playableModes,isCard,cameraCandidates,ResolutionPlan,viewingPlan,zoomBounds,clampZoom,clampPan,livePlaybackRate,shouldPlay,frameDelta,needsRenewal,nextRenewal,PlaybackEpoch,bootstrapHints,reusablePlayback,shouldObserveQuality,warmHandoffBudgetMs,benchmarkProfiles,benchmarkOutcome,OverlapGate,overlapBudgetMs,overlapCooldownMs}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));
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

const overlapId='0123456789abcdef0123456789abcdef';
const overlapSd='hc_'+overlapId+'_sd',overlapHigh='hc_'+overlapId+'_q3';
const overlapArgs={enabled:true,foreground:true,card:{id:overlapId,name:'Camera',ready:true,sd:overlapSd,hd:'hc_'+overlapId+'_hd',candidates:[overlapHigh,overlapSd]},source:overlapSd,target:overlapHigh,mode:'mse',ageMs:100,width:640,height:360,now:1000};
test('overlap requires opt-in, foreground, fresh exact registered SD and q3 MSE',()=>{
  for(const overrides of [{enabled:false},{foreground:false},{ageMs:1501},{ageMs:-1},{mode:'webrtc'},{source:overlapHigh},{target:'hc_'+overlapId+'_hd'},{width:320},{card:{...overlapArgs.card,ready:false}},{card:{...overlapArgs.card,candidates:[]}},{card:{...overlapArgs.card,sessionState:'checking'}},{now:NaN}]){
    assert.equal(new OverlapGate().begin({...overlapArgs,...overrides}),null);
  }
  const gate=new OverlapGate(),lease=gate.begin(overlapArgs);
  assert.deepEqual(lease,{token:1,deadline:1000+overlapBudgetMs});
});
test('single app-wide candidate, target frame commit and confirmed release cooldown',()=>{
  const g=new OverlapGate(),{token}=g.begin(overlapArgs);
  assert.equal(g.begin({...overlapArgs,now:1100}),null);
  assert.equal(g.decide(token,{now:1100,foreground:true}), 'wait');
  assert.equal(g.decide(token,{now:2500,foreground:true,rendered:true,width:2304,height:1296}),'commit');
  assert.equal(g.begin({...overlapArgs,now:2600}),null);
  assert.equal(g.decide(token,{now:2600,foreground:true}),'stale');
  assert.equal(g.released(token,2700,true),true);
  assert.equal(g.begin({...overlapArgs,now:2700+overlapCooldownMs-1}),null);
  const next=g.begin({...overlapArgs,now:2700+overlapCooldownMs});
  assert.equal(next.token,token+1);
  assert.equal(g.released(token,33000,true),false);
  assert.equal(g.decide(token,{now:33000,foreground:true}),'stale');
});
test('deadline wins over late frame; no retries after failure',()=>{
  const g=new OverlapGate(),{token,deadline}=g.begin(overlapArgs);
  assert.equal(g.decide(token,{now:deadline,foreground:true,rendered:true,width:2304,height:1296}),'timeout');
  assert.equal(g.released(token,deadline+100,true),true);
  assert.equal(g.begin({...overlapArgs,now:999999}),null);
});
test('wrong size, player failure and background cancellation all close the admission gate',()=>{
  for(const [input,expected] of [[{foreground:true,rendered:true,width:640,height:360},'resolution'],[{foreground:true,failed:true},'error'],[{foreground:false,rendered:true,width:2304,height:1296},'cancel']]){
    const g=new OverlapGate(),{token}=g.begin(overlapArgs);
    assert.equal(g.decide(token,{now:1200,...input}),expected);
    assert.equal(g.begin({...overlapArgs,now:1300}),null);
    assert.equal(g.released(token,1400,true),true);
    assert.equal(g.begin({...overlapArgs,now:999999}),null);
  }
});
test('release must be terminal, confirmed and monotonic; unknown cleanup disables further overlap',()=>{
  const g=new OverlapGate(),{token}=g.begin(overlapArgs);
  assert.equal(g.released(token,1200,true),false);
  assert.equal(g.decide(token,{now:2500,foreground:true,rendered:true,width:2304,height:1296}),'commit');
  assert.equal(g.released(token,2600,false),false);
  assert.equal(g.begin({...overlapArgs,now:999999}),null);
  const h=new OverlapGate(),lease=h.begin(overlapArgs);
  assert.equal(h.decide(lease.token,{now:900,foreground:true}),'cancel');
  assert.equal(h.released(lease.token,900,true),false);
  assert.equal(h.begin({...overlapArgs,now:999999}),null);
});
