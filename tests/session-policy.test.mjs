import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const code=readFileSync(new URL('../web/session-policy.js',import.meta.url),'utf8');
const {PlaybackPolicy,playableModes,isCard}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));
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
