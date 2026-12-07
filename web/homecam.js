import {VideoRTC} from './video-rtc.js';
import {PlaybackPolicy,playableModes,isCard,cameraCandidates,viewingPlan,zoomBounds,clampZoom,clampPan,livePlaybackRate,shouldPlay,frameDelta,needsRenewal,nextRenewal,canRestoreConnection,renewalPass,PlaybackEpoch,bootstrapHints,reusablePlayback,shouldObserveQuality,warmHandoffBudgetMs,benchmarkProfiles,benchmarkOutcome,mediaErrorCategory,nativeHandoffAllowed,mseBufferAttached,nativeBenchmarkResult,benchmarkSampleMs,energyDelta,handoffFrameReady,benchmarkCancelReason,watchdogFailure,settleBudgetMs,LocalRecovery,diagnosticSlot,runtimeHandoffPair,RuntimeHandoffGate,selectedRetentionMs,peerRetentionMs,retentionAllowed,retentionRemaining,stableLiveRate,bufferedAheadMs} from './session-policy.js';
const $=id=>document.getElementById(id);
const el=(tag,cls,text)=>{const node=document.createElement(tag);if(cls)node.className=cls;if(text)node.textContent=text;return node;};
let sequence=0;
const pending=new Map(), channel=window.HomeCamNative;
if(channel)channel.onmessage=e=>{
    let msg;try{msg=JSON.parse(e.data);}catch{return;}
    const entry=pending.get(msg.id);if(!entry)return;
    pending.delete(msg.id);clearTimeout(entry.timer);entry.resolve(msg);
};
function nativeCall(kind,fields={},timeout=6000){
    if(!channel)return Promise.reject(new Error('Secure local control unavailable'));
    const id=String(++sequence);
    return new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>{pending.delete(id);reject(new Error('Request timed out'));},timeout);
        pending.set(id,{resolve,reject,timer});
        try{channel.postMessage(JSON.stringify({id,kind,...fields}));}
        catch{clearTimeout(timer);pending.delete(id);reject(new Error('Local control unavailable'));}
    });
}
const event=t=>nativeCall('event',{event:t}).catch(()=>{});
const setupStatus=t=>{$('setupStatus').textContent=t;$('homeStatus').textContent=t;updateHomeStatus();};
function updateHomeStatus(){
    const allLive=sessions.size>0&&[...sessions.values()].every(s=>s.first!=null&&s.state.classList.contains('live'));
    $('homeStatus').hidden=allLive||!$('homeStatus').textContent;
    $('connection').classList.toggle('is-live',allLive);
    if(page==='home'&&!focused)$('connection').textContent=allLive?'Online':sessions.size?sessions.size+' '+(sessions.size===1?'camera':'cameras')+' · Local':'No cameras';
}
function cloudError(r){
    const seconds=Math.max(1,Number(r.headers.get('Retry-After')||0));
    if(r.status===423)return 'Account protection: Xiaomi requests paused. Check Mi Home. Try again in '+Math.ceil(seconds/60)+' min.';
    if(r.status===429)return 'Cloud cooldown. Try again in '+seconds+' seconds.';
    if(r.status===409)return 'Another request or verification is in progress.';
    return '';
}
async function controlFetch(name,params={},options={}){
    const query=new URLSearchParams(params).toString(),method=options.method||'GET';
    const cloud=(name==='xiaomi'&&(method==='POST'||!!params.id))||(name==='homecam/prepare'&&method==='POST');
    const msg=await nativeCall('request',{method,target:'api/'+name+(query?'?'+query:''),body:options.body?.toString()||''},cloud?95000:6000);
    const headers=new Headers();
    if(msg.retryAfter)headers.set('Retry-After',msg.retryAfter);
    return new Response([204,205,304].includes(msg.status)?null:msg.body,{status:msg.status,headers});
}
async function api(name,params={},options={}){
    const r=await controlFetch(name,params,options);
    event('API '+(options.method||'GET')+' '+name+' '+r.status);
    if(!r.ok)throw new Error(cloudError(r)||'Local request failed ('+r.status+'). Please try again.');
    return r;
}
let mediaTicket='';
const endpoint=(name,params={})=>new URL('api/'+name+'?'+new URLSearchParams({...params,ticket:mediaTicket}),location.href);
let active=true, cloudBusy=false, challengeType='verify', accountsLoaded=false, loadingAccounts=false;
let prefs={region:"i2",auto:false,wifi:false}, firstLogin=true, page="home", onboardingAttempted=false;
const renewalAttempts=new Set();
const sessionToast=status=>nativeCall("session-toast",{status}).catch(()=>{});
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
function applyAppearance(value){
    const theme=['system','light','dark'].includes(value?.appearance)?value.appearance:'dark';
    const oled=value?.oledBlack!==false;
    document.documentElement.dataset.theme=theme;
    document.documentElement.dataset.oled=String(oled);
    for(const input of document.querySelectorAll('input[name="appearance"]'))input.checked=input.value===theme;
    $('oledBlack').checked=oled;
}
let savingAppearance=false;
async function saveAppearance(){
    if(savingAppearance)return;
    savingAppearance=true;
    const inputs=[...document.querySelectorAll('input[name="appearance"]'),$('oledBlack')];
    const status=$('appearanceStatus');status.hidden=true;
    const appearance=document.querySelector('input[name="appearance"]:checked')?.value||'dark';
    for(const input of inputs)input.disabled=true;
    try{
        const r=await nativeCall('onboarding',{saveAppearance:true,appearance,oledBlack:$('oledBlack').checked});
        if(r.status!==200)throw Error('Appearance unavailable');
        const value=JSON.parse(r.body);prefs.appearance=value.appearance;prefs.oledBlack=value.oledBlack;applyAppearance(value);
    }catch{applyAppearance(prefs);status.textContent='Could not save appearance. Try again.';status.hidden=false;}
    finally{savingAppearance=false;for(const input of inputs)input.disabled=false;}
}

async function getPrefs(save=false){const r=await nativeCall("onboarding",save?{save:true,region:$('region').value,auto:$('auto').checked}:{});prefs=JSON.parse(r.body);applyAppearance(prefs);verbosePlayback=prefs.verbose===true;$('verbose').checked=verbosePlayback||protocolDebug;return prefs;}
const sessions=new Map();
let startupHints={};
let protocolDebug=false;
async function getProtocolDebug(enabled){
    try{const r=await nativeCall("protocol-debug",typeof enabled==="boolean"?{enabled}:{});if(r.status!==200)return;
        const was=protocolDebug;protocolDebug=JSON.parse(r.body).enabled===true;
        if(protocolDebug&&!was)for(const s of sessions.values())if(s.first!==null&&s.player)s.sampleProtocol();
    }catch{}
}
let nativeTesting=false, playbackTicker=null;
function syncPlaybackTicker(){
    const wanted=active&&!document.hidden&&page==='home'&&!nativeTesting&&sessions.size>0;
    if(wanted&&playbackTicker===null)playbackTicker=setInterval(()=>{for(const session of sessions.values())session.tick();},1000);
    else if(!wanted&&playbackTicker!==null){clearInterval(playbackTicker);playbackTicker=null;}
}
let focused=null, previousScroll=0, lastCameraOrder='', verbosePlayback=false;
const runtimeHandoffGate=new RuntimeHandoffGate();
const profileName=source=>source?.endsWith('_q3')?'3':source?.endsWith('_qauto')?'auto':source?.endsWith('_sd')?'sd':source?.endsWith('_hd')?'hd':'unknown';
const metric=n=>Math.max(0,Math.min(99999999,Math.round(Number.isFinite(n)?n:0)));
function videoCodec(raw){
    const s=String(raw||'').toLowerCase();
    return /h265|hevc|hvc1|hev1/.test(s)?'h265':/h264|avc1|avc3/.test(s)?'h264':/vp8/.test(s)?'vp8':/vp9|vp09/.test(s)?'vp9':/av1|av01/.test(s)?'av1':'unknown';
}
function audioCodec(raw){
    const s=String(raw||'').toLowerCase();
    return /mp4a|aac/.test(s)?'aac':/flac/.test(s)?'flac':/opus/.test(s)?'opus':/pcma/.test(s)?'pcma':/pcmu/.test(s)?'pcmu':'unknown';
}

class HomeVideo extends VideoRTC {
    oninit(){super.oninit();this.video.muted=true;this.video.autoplay=true;this.video.controls=false;}
    homecamMediaError(code){event('Media element error '+(this.disposed?'disposed':'active')+' '+mediaErrorCategory(code));}
    homecamLiveRate(gap){return stableLiveRate(gap,this.relaxedBuffer===true,this.video.playbackRate);}
    homecamMseBufferAttached(ms,sb){return mseBufferAttached(this.disposed,ms,sb);}
    homecamMseFailure(reason){
        if(this.disposed||this.mseFailed)return;
        this.mseFailed=true;
        event('MSE failure '+(['overflow','append','buffer','init'].includes(reason)?reason:'buffer'));
        this.onFailure?.('media');
    }
    onconnect(){return !this.disposed&&super.onconnect();}
    onopen(){
        if(this.disposed)return [];
        const modes=super.onopen();
        if(!modes.length){this.onFailure?.('negotiation');return modes;}
        this.onmessage.homecam=msg=>{
            if(!this.disposed&&msg.type==='error')this.onFailure?.('negotiation');
        };
        return modes;
    }
    onclose(){
        // A deliberate MSE/RTC switch or destruction is not a fault.
        if(this.disposed||this.wsState===WebSocket.CLOSED)return false;
        this.ws=null;this.wsState=WebSocket.CLOSED;
        this.onFailure?.("socket");
        return false; // The per-camera controller is the only reconnect owner.
    }
}
customElements.define('homecam-video',HomeVideo);

class CameraSession {
    constructor(card){
        this.number=diagnosticSlot(card);this.card=card;this.modes=playableModes();this.policy=new PlaybackPolicy(this.modes);
        this.expanded=false;this.audioWanted=false;this.audioPlayer=null;this.audioTimer=null;
        this.zoom=1;this.panX=0;this.panY=0;this.fill=false;this.pointers=new Map();this.gesture=null;this.controlTimer=null;this.tapTimer=null;this.lastTap=0;
        this.hints=bootstrapHints(startupHints,card.id);this.plans=[viewingPlan(card,this.modes,false,this.hints[0]),viewingPlan(card,this.modes,true,this.hints[1])];this.plan=this.plans[0];
        this.lifecycle=new PlaybackEpoch();this.checkingFailure=false;this.localRecovery=new LocalRecovery();
        this.player=null;this.timer=null;this.frameId=0;this.handoff=null;this.peerTimer=null;this.peerDeadline=0;
        this.node=el('article','card');this.view=el('div','view');this.overlay=el('div','placeholder','Connecting…');
        this.view.append(this.overlay);
        this.motorBusy=false;this.motorLast=0;this.motorState='inactive';this.motorCheck=0;this.motorNotice=el('span','motor-notice');this.motorNotice.setAttribute('role','status');
        this.dpad=el('div','dpad');this.dpad.hidden=true;this.dpad.setAttribute('aria-label','Experimental camera pan and tilt');
        this.dpadButtons=[];
        for(const [direction,arrow] of [['up','↑'],['left','←'],['right','→'],['down','↓']]){
            const button=el('button','motor-'+direction,arrow);button.type='button';button.setAttribute('aria-label','Move camera '+direction);button.disabled=true;
            button.onclick=()=>this.moveCamera(direction);this.dpadButtons.push(button);this.dpad.append(button);
        }
        this.dpad.append(this.motorNotice);this.node.append(this.dpad);
        const meta=el('div','meta'),row=el('div','row between');this.meta=meta;meta.dataset.zoom='1×';this.title=el('span','name',card.name);this.state=el('span','state','Connecting');
        this.state.setAttribute('role','status');row.append(this.title,this.state);
        this.stats=el('div','stats');const actions=el('div','actions');
        this.retry=el('button',null,'Retry');this.retry.onclick=()=>{if(canRestoreConnection(this.card)){restoreConnection(this);return;}this.localRecovery.reset();this.resetPlan();this.recheck();};
        this.audio=el('button','audio-toggle','Unmute');this.setAudioLabel('Unmute');this.audio.onclick=()=>{this.toggleAudio();if(this.expanded)this.showControls();};
        this.full=el('button','expand-control','Fullscreen');this.full.setAttribute('aria-label','Fullscreen');this.full.onclick=()=>this.fullscreen();
        this.fitButton=el('button',null,'Fill');this.fitButton.hidden=true;this.fitButton.onclick=()=>{this.fill=!this.fill;this.fitButton.textContent=this.fill?'Fit':'Fill';this.resetZoom();this.showControls();};
        this.resetButton=el('button',null,'Reset zoom');this.resetButton.hidden=true;this.resetButton.onclick=()=>{this.resetZoom();this.showControls();};
        this.nativeButton=el('button',null,'Native');this.nativeButton.hidden=true;this.nativeButton.onclick=()=>this.nativeTest();
        const more=el('details','player-more'),summary=el('summary',null,'⋯'),moreItems=el('div');summary.setAttribute('aria-label','More playback controls');moreItems.append(this.resetButton,this.nativeButton);more.append(summary,moreItems);this.more=more;actions.append(this.retry,this.audio,this.fitButton,more,this.full);const bottom=el('div','row between');bottom.append(this.stats,actions);meta.append(row,bottom);this.node.append(this.view,meta);
        this.view.setAttribute('role','button');this.view.setAttribute('tabindex','0');this.view.setAttribute('aria-label','Open '+card.name+' fullscreen');
        this.view.onclick=()=>{if(!this.expanded)this.fullscreen();};
        this.view.addEventListener('keydown',e=>{if(!this.expanded&&(e.key==='Enter'||e.key===' ')){e.preventDefault();this.fullscreen();}});
        this.view.addEventListener('pointerdown',e=>this.pointerDown(e));
        this.view.addEventListener('pointermove',e=>this.pointerMove(e));
        this.view.addEventListener('pointerup',e=>this.pointerEnd(e,false));
        this.view.addEventListener('pointercancel',e=>this.pointerEnd(e,true));
        meta.addEventListener('pointerdown',()=>{if(this.expanded)this.showControls();});
        this.retry.hidden=this.audio.hidden=this.full.hidden=true;
    }
    setAudioLabel(label){
        this.audio.textContent=label;this.audio.setAttribute('aria-label',label);
        if(label==='Mute'||label==='Unmute')this.audio.dataset.audio=label==='Mute'?'on':'off';
        else delete this.audio.dataset.audio;
    }
    trace(message){event("Playback C"+this.number+" "+(this.expanded?"full":"home")+" "+message);}
    setStatus(text,live=false,overlay=text){
        this.state.textContent=text;this.state.classList.toggle('live',live);if(!live)delete this.state.dataset.quality;
        this.overlay.textContent=overlay;this.overlay.hidden=live;this.overlay.classList.toggle('offline',/unavailable|paused|restore|offline/i.test(text+' '+overlay));
        this.audio.hidden=!live;this.full.hidden=!live&&!this.expanded;
        this.updateMotorControls(live);
        if(this.expanded&&!live)this.showControls();
        if(this.expanded&&live)this.showControls();
        updateHomeStatus();
    }
    saveHint(source,mode,pixels){
        if(!(this.expanded?pixels>=2304*1296:source===this.card.sd&&pixels<=640*360))return;
        const i=Number(this.expanded);this.hints[i]={source,mode,pixels};
        nativeCall('playback-hint',{camera:this.card.id,slot:this.expanded?'full':'home',save:true,source,mode,pixels}).catch(()=>{});
    }
    resetPlan(){
        this.policy.reset();this.retryMode=null;
        this.plans=[viewingPlan(this.card,this.modes,false,this.hints[0]),viewingPlan(this.card,this.modes,true,this.hints[1])];
        this.plan=this.plans[Number(this.expanded)];
    }
    setExpanded(value){
        if(this.expanded===value)return;
        const old=profileName(this.currentSource||this.plan.source);
        const nextPlan=this.plans[Number(value)];
        const now=performance.now(),job=!value?this.handoff:null;
        const returning=!!job&&job.from===nextPlan.source;
        const retain=!this.handoff&&this.eligible()&&this.player&&this.card.ready&&!this.checkingFailure&&
            reusablePlayback(nextPlan,this.currentSource,this.currentMode,this.first!=null,now-this.lastFrame);
        const v=this.player?.video,key=this.card.id+':'+(value?'up':'down');
        let refused=null,lease=null;
        if(!returning&&!retain&&$('runtimeHandoff').checked){
            if(sessions.size>2)refused='limit';
            else if(this.handoff||cloudBusy||this.motorBusy||this.checkingFailure||!this.eligible()||this.first===null||!v)refused='ineligible';
            else if(!runtimeHandoffPair(this.card,this.currentSource,nextPlan.source,this.currentMode,nextPlan.mode,
                v.videoWidth,v.videoHeight,now-this.lastFrame,!!v.requestVideoFrameCallback))refused='profile';
            else {refused=runtimeHandoffGate.reason(now,key);if(!refused)lease=runtimeHandoffGate.acquire(now,key);}
        }
        for(const s of sessions.values())s.mute();
        if(returning){
            job.returning=true;this.lifecycle.invalidate();
        }else if(lease){
            this.lifecycle.invalidate();
            this.handoff={lease,old:this.player,from:this.currentSource,to:nextPlan.source,candidate:null,callback:0,adopted:false,
                retainUntil:value?now+selectedRetentionMs:0,retained:null,retainedCallback:0,retainedLast:null,retainedTimer:null,releasing:false,returning:false};
        }else if(!retain)this.stop("switch");else this.lifecycle.invalidate();
        this.expanded=value;this.policy.reset();this.retryMode=null;
        this.plan=nextPlan;this.probeObserved=false;this.qualityProbeAt=performance.now();
        this.trace("switch "+old+" to "+profileName(this.plan.source)+" "+(value?"fullscreen":"home"));
        this.full.textContent=value?'Close':'Fullscreen';this.full.setAttribute('aria-label',value?'Back to cameras':'Fullscreen');this.full.hidden=false;if(!value)this.more.open=false;
        this.node.classList.toggle('expanded',value);
        this.motorCheck++;this.motorState='inactive';this.motorNotice.textContent='Connecting…';this.updateMotorControls(false);
        this.fitButton.hidden=this.resetButton.hidden=this.nativeButton.hidden=!value;
        this.fill=false;this.fitButton.textContent='Fill';this.resetZoom();this.clearGestures();
        this.node.classList.remove('controls-hidden');
        if(value)this.showControls();
        if(refused)this.trace('handoff refused '+refused);
        if(returning){
            this.setStatus('Switching quality…',true,'');this.applyZoom();
            this.returnRuntimeHandoff(job).catch(()=>this.runtimeException(job));
        }else if(retain){
            this.trace('handoff reuse '+profileName(this.currentSource)+' '+this.currentMode);
            this.setStatus('Live',true,'');this.applyZoom();
            if(value)this.checkMotor();
            this.observeQuality();
        }else if(lease){
            this.setStatus('Switching quality…',true,'');this.applyZoom();
            const job=this.handoff;
            this.runRuntimeHandoff(job).catch(()=>this.runtimeException(job));
        }else this.start();
    }
    update(card){
        const changed=cameraCandidates(card).join()!==cameraCandidates(this.card).join(),wasReady=this.card.ready;
        this.card=card;this.number=diagnosticSlot(card);this.title.textContent=card.name;this.updateMotorControls(this.first!==null);
        if(changed||wasReady!==card.ready){this.stop("refresh");this.resetPlan();}
        if(!this.player&&!this.timer)this.start();
    }
    eligible(){return !nativeTesting&&shouldPlay(active,document.hidden,page,focused?.card.id||null,this.card.id);}
    suspend(){this.mute();this.stop('hidden');this.setStatus('Paused');}
    clearPeerHold(){
        if(this.peerTimer!==null)clearTimeout(this.peerTimer);
        this.peerTimer=null;this.peerDeadline=0;
    }
    holdPeer(){
        const p=this.player,v=p?.video,now=performance.now();
        if(!v||this.first===null||this.handoff||this.checkingFailure||runtimeHandoffGate.disabled||
            !retentionAllowed(sessions.size,$('runtimeHandoff').checked,this.card.ready,this.currentSource,this.card.sd,this.currentMode,
                v.videoWidth,v.videoHeight,now-this.lastFrame,!!v.requestVideoFrameCallback))return false;
        this.mute();this.clearPeerHold();this.peerDeadline=now+peerRetentionMs;
        this.trace('retention peer held');
        this.peerTimer=setTimeout(()=>{
            this.clearPeerHold();
            if(this.player===p&&!this.eligible()){this.trace('retention peer expired');this.suspend();}
        },peerRetentionMs);
        return true;
    }
    async resumePeer(){
        if(this.peerTimer===null)return;
        const p=this.player,v=p?.video,deadline=this.peerDeadline,token=this.lifecycle.token();
        this.clearPeerHold();
        const valid=()=>this.player===p&&this.lifecycle.current(token)&&this.eligible()&&!focused;
        const fresh=()=>v&&retentionRemaining(deadline,performance.now())>0&&
            retentionAllowed(sessions.size,true,this.card.ready,this.currentSource,this.card.sd,this.currentMode,
                v.videoWidth,v.videoHeight,performance.now()-this.lastFrame,!!v.requestVideoFrameCallback);
        // Hidden WebView composition can throttle frame callbacks. Give the
        // same visible player a short chance to prove freshness, no new dial.
        const until=Math.min(deadline,performance.now()+300);
        while(valid()&&!fresh()&&performance.now()<until)await sleep(50);
        if(!valid())return;
        if(fresh()){this.trace('retention peer reuse');this.setStatus('Live',true,'');}
        else if(this.player){this.trace('retention peer stale');this.stop('switch');this.start();}
    }
    async warmSuspend(){
        const p=this.player,source=this.currentSource,token=this.lifecycle.token();
        this.mute();
        if(p&&this.first!==null&&source&&active&&!document.hidden&&page==='home'){
            // Bound decoder overlap while the existing producer attaches a no-op hold.
            // The warm request never initiates a camera dial; late acknowledgements
            // after leaving Home release leases rather than restoring playback.
            let timer;
            const request=controlFetch('homecam/warm',{src:source},{method:'POST'}).then(r=>{
                if(!active||document.hidden||page!=='home')releaseWarm();
                if(r.ok&&this.lifecycle.current(token)&&this.player===p)this.trace('warm held');
            }).catch(()=>{});
            try{await Promise.race([request,new Promise(resolve=>{timer=setTimeout(resolve,warmHandoffBudgetMs);})]);}
            finally{clearTimeout(timer);}
        }
        if(!this.eligible()&&this.player===p&&this.lifecycle.current(token))this.suspend();
    }
    start(){
        if(!this.eligible()){this.setStatus('Paused');return;}
        if(this.player||this.timer||this.checkingFailure)return;
        this.retry.hidden=true;this.retry.textContent='Retry';
        if(!this.card.ready){
            if(this.card.sessionState==='unreachable'){this.setStatus('Camera unreachable',false,'Saved credentials retained');this.retry.hidden=false;this.scheduleLocalRecovery();}
            else if(canRestoreConnection(this.card)){
                this.retry.textContent='Restore via Xiaomi';this.retry.hidden=false;
                this.setStatus('Connection unavailable',false,'Restore this camera’s connection using Xiaomi.');
            }
            else if(renewalAttempts.has(this.card.id))this.setStatus('Connection unavailable',false,'Automatic connection attempt completed');
            else this.setStatus('Connecting…',false,'Establishing local connection');
            return;
        }
        const mode=this.plan.locked?(this.retryMode||this.plan.mode):this.plan.mode;
        const source=this.plan.source;
        if(!mode||!source){this.setStatus('Connection unavailable');this.retry.hidden=false;return;}
        this.setStatus('Connecting…');this.stats.textContent='';
        const p=document.createElement('homecam-video');this.player=p;
        p.mode=mode;p.pcConfig={...p.pcConfig,iceServers:[]};p.background=false;p.visibilityCheck=false;p.visibilityThreshold=0;
        this.view.insertBefore(p,this.overlay);
        this.bindPlayer(p,source,mode,performance.now());
        p.src=endpoint('ws',{src:source});
    }
    bindPlayer(p,source,mode,started){
        p.homecamBinding?.abort();
        const binding=new AbortController();p.homecamBinding=binding;
        const opts={signal:binding.signal};
        p.onFailure=reason=>{if(this.player===p)this.fail(reason);};
        this.started=started;this.lastFrame=performance.now();this.first=null;this.lastMediaTime=-1;
        this.currentSource=source;this.currentMode=mode;this.lastSample=performance.now();
        this.lastFrames=null;this.lastDropped=null;this.waitCount=0;this.lastWait=null;this.stableSince=null;
        this.trace("start "+profileName(source)+" "+mode);
        const video=p.video;
        video.addEventListener('error',()=>{if(this.player===p)this.fail("media");},opts);
        for(const type of ["playing","waiting","stalled","resize"]){video.addEventListener(type,()=>{if(this.player===p&&verbosePlayback)this.trace("media "+type);},opts);}
        video.addEventListener('waiting',()=>{
            if(this.player!==p||this.first===null)return;
            const now=performance.now();
            this.waitCount=this.lastWait!==null&&now-this.lastWait<=10000?this.waitCount+1:1;
            this.lastWait=now;this.stableSince=null;
            if(this.waitCount>=2&&!p.relaxedBuffer){p.relaxedBuffer=true;this.trace('buffer relaxed');}
        },opts);
        video.addEventListener('resize',()=>{if(this.player===p)this.applyZoom();},opts);
        this.applyZoom();
        video.addEventListener('playing',()=>{if(this.player===p&&!video.requestVideoFrameCallback)this.frame();},opts);
        if(video.requestVideoFrameCallback){
            const cb=()=>{if(this.player!==p)return;this.frame();this.frameId=video.requestVideoFrameCallback(cb);};
            this.frameId=video.requestVideoFrameCallback(cb);
        }
        this.probeObserved=false;this.qualityProbeAt=performance.now();
        this.currentSource=source;
    }
    closeRuntimeCandidate(job){
        const p=job.candidate;job.candidate=null;
        if(!p)return;
        p.disposed=true;
        if(job.callback&&p.video.cancelVideoFrameCallback)p.video.cancelVideoFrameCallback(job.callback);
        clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();p.remove();
    }
    closeRetained(job,dispose=true){
        const p=job.retained;job.retained=null;
        if(job.retainedTimer!==null)clearTimeout(job.retainedTimer);
        job.retainedTimer=null;
        if(!p)return null;
        if(job.retainedCallback)p.video.cancelVideoFrameCallback?.(job.retainedCallback);
        job.retainedCallback=0;job.retainedBinding?.abort();p.onFailure=null;
        if(dispose){p.disposed=true;clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();p.remove();}
        return p;
    }
    cancelRuntimeHandoff(){
        const job=this.handoff;if(!job)return;
        this.handoff=null;
        const clean=!job.candidate&&!job.adopted&&!job.releasing;
        runtimeHandoffGate.finish(job.lease,performance.now(),false,clean);
        this.closeRuntimeCandidate(job);this.closeRetained(job);
        this.trace('handoff runtime cancelled');
    }
    runtimeException(job){
        if(this.handoff!==job)return;
        this.stop('switch');this.setStatus('Connection unavailable',false,'Try again');this.retry.hidden=false;
    }
    currentRuntime(job){
        return this.handoff===job&&runtimeHandoffGate.owns(job.lease)&&this.eligible()&&this.card.ready&&sessions.get(this.card.id)===this;
    }
    keepCurrentQuality(){
        const v=this.player?.video;
        if(v&&this.first!==null){
            this.plan.best={source:this.currentSource,mode:this.currentMode,pixels:v.videoWidth*v.videoHeight};
            this.plan.locked=true;this.probeObserved=true;this.setStatus('Live',true,'');
            if(this.expanded)this.checkMotor();
        }
    }
    finishRuntime(job,success,clean){
        if(!this.currentRuntime(job))return;
        this.handoff=null;runtimeHandoffGate.finish(job.lease,performance.now(),success,clean);
        this.trace(clean?(success?'handoff runtime pass':'handoff runtime fallback'):'handoff runtime blocked');
        if(job.returning&&this.currentSource!==this.plan.source){
            if(clean)this.switchQuality();else this.keepCurrentQuality();
        }else if(job.returning&&this.player&&this.first!==null){
            this.setStatus('Live',true,'');this.observeQuality();
        }
    }
    async releaseRuntimeRetained(job){
        if(!this.currentRuntime(job)||job.releasing)return;
        job.releasing=true;
        if(job.retained){if(job.retainedTimer!==null)this.trace('retention selected expired');this.closeRetained(job);}
        const states=await observeIdle(()=>this.currentRuntime(job),[[job.from,'old']]);
        if(this.currentRuntime(job))this.finishRuntime(job,true,states.every(s=>s==='idle'));
    }
    async returnRuntimeHandoff(job){
        if(!this.currentRuntime(job)||job.releasing)return;
        if(!job.adopted){
            // Return before q3 commits: the original SD player never stopped.
            const opened=!!job.candidate;this.closeRuntimeCandidate(job);
            job.releasing=true;
            const states=opened?await observeIdle(()=>this.currentRuntime(job),[[job.to,'high']]):['idle'];
            if(this.currentRuntime(job)){this.trace('retention selected original');this.finishRuntime(job,false,states.every(s=>s==='idle'));}
            return;
        }
        const p=job.retained,v=p?.video;
        const fresh=()=>v&&retentionRemaining(job.retainUntil,performance.now())>0&&
            handoffFrameReady('sd',v.videoWidth,v.videoHeight,job.retainedLast===null?-1:performance.now()-job.retainedLast,false,!!v.requestVideoFrameCallback);
        const until=Math.min(job.retainUntil,performance.now()+300);
        while(this.currentRuntime(job)&&!job.releasing&&job.retained===p&&!fresh()&&performance.now()<until)await sleep(50);
        if(!this.currentRuntime(job)||job.releasing)return;
        if(!fresh()){this.trace('retention selected stale');await this.releaseRuntimeRetained(job);return;}
        const now=performance.now();
        // Reuse the already decoded original SD element without a new socket.
        job.releasing=true;this.closeRetained(job,false);
        const high=this.player;this.player=p;
        high.homecamBinding?.abort();high.disposed=true;
        if(this.frameId)high.video.cancelVideoFrameCallback?.(this.frameId);
        clearTimeout(high.reconnectTID);clearTimeout(high.disconnectTID);high.ondisconnect();high.remove();
        this.frameId=0;p.classList.remove('handoff-candidate');
        this.bindPlayer(p,job.from,'mse',now);this.frame();this.applyZoom();
        this.trace('retention selected reuse');
        const states=await observeIdle(()=>this.currentRuntime(job),[[job.to,'high']]);
        if(this.currentRuntime(job))this.finishRuntime(job,true,states.every(s=>s==='idle'));
    }
    async runRuntimeHandoff(job){
        const valid=()=>this.currentRuntime(job)&&!job.returning&&
            this.player===(job.adopted?job.player:job.old)&&this.plan.source===job.to;
        const oldFresh=()=>{
            const v=job.old.video;
            return runtimeHandoffPair(this.card,job.from,job.to,'mse','mse',v.videoWidth,v.videoHeight,performance.now()-this.lastFrame,!!v.requestVideoFrameCallback);
        };
        const keepOld=()=>this.keepCurrentQuality();
        this.trace('handoff runtime start');
        let states=await observeIdle(valid,[[job.to,'high']]);
        if(!valid())return;
        if(!states.every(s=>s==='idle')||!oldFresh()){
            const clean=states.every(s=>s==='idle');
            this.handoff=null;runtimeHandoffGate.finish(job.lease,performance.now(),false,clean);
            this.trace(clean?'handoff refused stale':'handoff runtime blocked');
            if(clean)this.switchQuality();else keepOld();return;
        }
        const p=document.createElement('homecam-video');job.candidate=p;
        p.classList.add('handoff-candidate');p.mode='mse';p.pcConfig={...p.pcConfig,iceServers:[]};
        p.background=false;p.visibilityCheck=false;p.visibilityThreshold=0;
        let failed=false,first=null,last=null;
        const started=performance.now(),deadline=started+3000;
        p.onFailure=()=>{failed=true;};
        this.view.insertBefore(p,this.overlay);
        const v=p.video;
        v.addEventListener('error',()=>{if(!job.adopted)failed=true;});
        const profile=job.to===this.card.sd?'sd':'high';
        const onframe=()=>{
            if(!valid()||job.candidate!==p)return;
            const now=performance.now();
            if(handoffFrameReady(profile,v.videoWidth,v.videoHeight,0,failed,true)){
                if(first===null)first=now;last=now;
            }
            job.callback=v.requestVideoFrameCallback(onframe);
        };
        if(v.requestVideoFrameCallback)job.callback=v.requestVideoFrameCallback(onframe);
        else failed=true;
        if(!failed)p.src=endpoint('ws',{src:job.to});
        while(valid()&&!failed&&first===null&&performance.now()<deadline)await sleep(50);
        if(!valid())return;
        if(failed||first===null||first>deadline||!oldFresh()||
            !handoffFrameReady(profile,v.videoWidth,v.videoHeight,last===null?-1:performance.now()-last,failed,!!v.requestVideoFrameCallback)){
            job.releasing=true;this.closeRuntimeCandidate(job);
            states=await observeIdle(()=>this.currentRuntime(job),[[job.to,profile]]);
            if(!this.currentRuntime(job))return;
            const clean=states.every(s=>s==='idle');
            this.handoff=null;runtimeHandoffGate.finish(job.lease,performance.now(),false,clean);
            this.trace(clean?'handoff runtime fallback':'handoff runtime blocked');
            if(job.returning){this.setStatus('Live',true,'');this.observeQuality();}
            else if(clean)this.switchQuality();else keepOld();
            return;
        }
        // Promote the already-decoded candidate; never reconnect it to commit.
        if(job.callback)v.cancelVideoFrameCallback?.(job.callback);
        job.candidate=null;job.adopted=true;job.player=p;
        const old=job.old;this.player=p;old.homecamBinding?.abort();
        if(this.frameId)old.video.cancelVideoFrameCallback?.(this.frameId);
        this.frameId=0;job.retained=old;old.video.muted=true;
        old.classList.add('handoff-candidate');p.classList.remove('handoff-candidate');
        const remaining=retentionRemaining(job.retainUntil,performance.now());
        // Keep the original SD only until the absolute fullscreen-entry cap.
        // The global lease stays occupied until the extra consumer is idle.
        if(remaining>0&&job.from===this.card.sd&&sessions.size<=2){
            job.retainedLast=this.lastFrame;
            const rv=old.video;job.retainedBinding=new AbortController();
            const release=()=>this.releaseRuntimeRetained(job).catch(()=>this.runtimeException(job));
            old.onFailure=release;rv.addEventListener('error',release,{signal:job.retainedBinding.signal});
            const onRetainedFrame=()=>{
                if(!this.currentRuntime(job)||job.retained!==old)return;
                if(rv.videoWidth===640&&rv.videoHeight===360)job.retainedLast=performance.now();
                job.retainedCallback=rv.requestVideoFrameCallback(onRetainedFrame);
            };
            job.retainedCallback=rv.requestVideoFrameCallback(onRetainedFrame);
            job.retainedTimer=setTimeout(release,remaining);
            this.trace('retention selected held');
        }
        this.bindPlayer(p,job.to,'mse',started);this.frame();this.applyZoom();
        if(job.retainedTimer===null)await this.releaseRuntimeRetained(job);
    }
    frame(){
        const now=performance.now();this.lastFrame=now;
        if(this.first===null){this.first=now;this.qualityProbeAt=now;event('Camera first frame '+Math.round(now-this.started)+' ms');const v=this.player.video;this.trace('first '+profileName(this.currentSource)+' '+this.currentMode+' '+metric(v.videoWidth)+'x'+metric(v.videoHeight)+' '+metric(now-this.started)+' ms');this.setStatus('Live',true,'');if(v.videoWidth&&v.videoHeight){const label=(v.videoWidth>=2304&&v.videoHeight>=1296?'2K · ':v.videoWidth<=640?'SD · ':'')+v.videoWidth+'×'+v.videoHeight;this.stats.textContent=label+' · Local';this.state.dataset.quality=label;}if(protocolDebug)this.sampleProtocol();if(this.expanded)this.checkMotor();if(this.audioWanted)this.startAudio();
            // Only a target-size frame can lock the plan on the frame callback;
            // fallback switches run in tick, avoiding reentrant player teardown.
            if(v.videoWidth*v.videoHeight>=this.plan.targetPixels)this.observeQuality();
        }
        if(this.stableSince===null)this.stableSince=now;
    }
    tick(){
        const p=this.player;if(!p)return;
        if(!this.eligible()){
            if(this.peerTimer!==null&&performance.now()>=this.peerDeadline){this.clearPeerHold();this.suspend();}
            return;
        }
        const v=p.video;
        if(!v.requestVideoFrameCallback&&v.currentTime!==this.lastMediaTime&&v.readyState>=2){this.lastMediaTime=v.currentTime;this.frame();}
        const now=performance.now();
        if(this.first!==null){
            if(verbosePlayback&&now-this.lastSample>=10000&&!p.homecamSampling)this.sample(p,v.getVideoPlaybackQuality?.());
            if(this.stableSince!==null&&now-this.stableSince>=15000&&now-this.lastFrame<=1000){
                if(this.policy.failures)this.policy.stable();
                if(p.relaxedBuffer&&this.lastWait!==null&&now-this.lastWait>=30000){
                    p.relaxedBuffer=false;this.waitCount=0;this.trace('buffer normal');
                }
            }
            const stats=(v.videoWidth?(v.videoWidth>=2304&&v.videoHeight>=1296?'2K · ':v.videoWidth<=640?'SD · ':'')+v.videoWidth+'×'+v.videoHeight:'Video')+' · Local';
            if(this.stats.textContent!==stats){this.stats.textContent=stats;this.state.dataset.quality=stats.replace(' · Local','');}
            if(!this.handoff&&this.observeQuality())return;
        }
        if(this.eligible()){const failure=watchdogFailure(this.first,this.lastFrame,performance.now());if(failure)this.fail(failure);}
    }
    observeQuality(){
        const v=this.player?.video;
        if(!v||this.first===null||this.probeObserved||!shouldObserveQuality(this.plan,v.videoWidth,v.videoHeight,performance.now()-this.qualityProbeAt,this.expanded))return false;
        this.probeObserved=true;
        const profile=profileName(this.plan.source);
        event('Quality '+profile+' '+v.videoWidth+'x'+v.videoHeight);
        const action=this.plan.observe(v.videoWidth,v.videoHeight);
        if(action==='stay'&&this.plan.locked)this.saveHint(this.currentSource,this.currentMode,v.videoWidth*v.videoHeight);
        if(action==='next'||action==='best'){this.trace('switch '+profile+' to '+profileName(this.plan.source)+' '+(action==='best'?'best':'probe'));this.switchQuality();return true;}
        return false;
    }
    async sampleProtocol(){
        if(!protocolDebug||!this.player||!this.currentSource)return;
        const player=this.player,source=this.currentSource;
        let info={protocol:"unavailable",scope:"unknown",model:"unknown"},status="local-error";
        for(let attempt=0;attempt<3;attempt++){
            if(!protocolDebug||this.player!==player||this.currentSource!==source)return;
            try{
                const r=await controlFetch("homecam/protocol",{src:source});
                status=[200,400,404,409,503].includes(r.status)?String(r.status):"other";
                if(r.ok){info=await r.json();break;}
                if(r.status!==409||attempt===2)break;
                await sleep(200);
            }catch{status="local-error";break;}
        }
        if(protocolDebug&&this.player===player&&this.currentSource===source)nativeCall("protocol-event",{camera:"C"+this.number,protocol:info.protocol,scope:info.scope,model:info.model,status}).catch(()=>{});
    }
    async sample(p,quality){
        const now=performance.now(),elapsed=now-this.lastSample;
        const frames=metric(quality?.totalVideoFrames),dropped=metric(quality?.droppedVideoFrames);
        const baseline=this.lastFrames!==null&&this.lastDropped!==null;
        const interval=baseline?frameDelta(frames,dropped,this.lastFrames,this.lastDropped,elapsed):{frames:0,dropped:0,fps:0};
        const fps=quality?metric(interval.fps):0;
        this.lastSample=now;this.lastFrames=quality?frames:null;this.lastDropped=quality?dropped:null;
        if(!baseline||!quality)return;
        const v=p.video;
        const buffered=Math.max(0,bufferedAheadMs(v.buffered,v.currentTime));
        let vc=videoCodec(p.mseCodecs),ac=audioCodec(p.mseCodecs);
        if(p.mode==='mse'&&ac==='unknown')ac='none';
        if(p.pc){
            p.homecamSampling=true;
            try{
                const reports=await p.pc.getStats();
                for(const report of reports.values()){
                    if(report.type!=='inbound-rtp'||!report.codecId)continue;
                    const mime=reports.get(report.codecId)?.mimeType||'';
                    if(mime.startsWith('video/'))vc=videoCodec(mime);
                    if(mime.startsWith('audio/'))ac=audioCodec(mime);
                }
                if(!v.srcObject?.getAudioTracks?.().length)ac='none';
            }catch{}finally{p.homecamSampling=false;}
        }
        if(this.player!==p||!verbosePlayback)return;
        this.trace('sample '+profileName(this.currentSource)+' '+this.currentMode+' '+metric(v.videoWidth)+'x'+metric(v.videoHeight)+' video '+vc+' audio '+ac+' fps '+fps+' frames '+interval.frames+' dropped '+interval.dropped+' buffered '+buffered+' ms');
    }
    stop(reason="other"){
        this.clearPeerHold();this.cancelRuntimeHandoff();
        this.lifecycle.invalidate();this.checkingFailure=false;
        this.motorCheck++;this.motorState='inactive';this.updateMotorControls(false);
        if(this.player)this.trace("stop "+reason);
        this.stopAudio();
        if(this.timer!==null){clearTimeout(this.timer);this.timer=null;}
        const p=this.player;this.player=null;
        if(p){p.homecamBinding?.abort();p.disposed=true;if(this.frameId&&p.video.cancelVideoFrameCallback)p.video.cancelVideoFrameCallback(this.frameId);clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();p.remove();}
        this.frameId=0;this.first=null;this.setAudioLabel(this.audioWanted?'Connecting audio…':'Unmute');
    }
    switchQuality(){
        this.stop("switch");
        if(!this.eligible())return;
        this.setStatus('Optimizing quality…');
        // Closing the old consumer is synchronous locally; engine dial admission
        // handles a genuinely busy camera. No unconditional sleep on quality change.
        this.start();
    }
    async fail(reason="unknown"){
        if(!this.player||this.checkingFailure)return;
        this.trace("failure "+reason+" "+profileName(this.currentSource)+" "+this.currentMode);
        this.stop("failure");
        if(!this.eligible())return;
        this.checkingFailure=true;
        const token=this.lifecycle.token();
        const current=()=>this.lifecycle.current(token)&&sessions.get(this.card.id)===this&&!this.player&&this.eligible();
        let status;
        try{
            status=await(await api('homecam/prepare',{src:this.card.hd})).json();
            // Only a genuinely in-flight same-camera dial triggers bounded local status checks.
            // No repeated camera dial and no cloud traffic while it is in progress.
            const deadline=performance.now()+settleBudgetMs;
            while(status?.sessionState==='checking'&&current()&&performance.now()<deadline){
                await sleep(500);
                if(!current())return;
                status=await(await api('homecam/prepare',{src:this.card.hd})).json();
            }
        }catch{}
        if(!current())return;
        this.checkingFailure=false;
        if(status&&['rejected','unreachable','expired','missing','auth-unknown'].includes(status.sessionState)){
            const prior=this.card.sessionState;
            this.card={...this.card,ready:false,sessionState:status.sessionState};this.start();
            if(prior!==status.sessionState&&status.sessionState==='unreachable')sessionToast('unreachable');
            if(prior!==status.sessionState&&status.sessionState==='rejected')sessionToast('rejected');
            if(needsRenewal(this.card))automaticRenewal();
            return;
        }
        if(status?.sessionState!=='ready'){
            this.setStatus('Connection unavailable',false,status?.sessionState==='checking'?'Local connection still busy':'Local status unavailable');this.retry.hidden=false;return;
        }
        // A settled dial still consumes the ordinary finite fallback budget.
        this.setStatus('Reconnecting…');this.stats.textContent='';
        if(!this.plan.locked){
            const old=profileName(this.currentSource);
            const action=this.plan.failure();
            if(action!=='failed')this.trace('switch '+old+' to '+profileName(this.plan.source)+' fallback');
            if(action==='failed'){this.setStatus('Connection unavailable');this.retry.hidden=false;return;}
            this.timer=setTimeout(()=>{this.timer=null;this.start();},1000);
            return;
        }
        const delay=this.policy.fail();
        this.retryMode=this.modes[(this.modes.indexOf(this.retryMode||this.plan.mode)+1)%this.modes.length];
        if(delay===null||this.policy.failures>=Math.max(1,this.modes.length)){
            const old=profileName(this.currentSource);
            const action=this.plan.rejectSelected();this.policy.reset();this.retryMode=null;
            if(action!=='failed')this.trace('switch '+old+' to '+profileName(this.plan.source)+' fallback');
            if(action==='failed'){this.setStatus('Connection unavailable');this.retry.hidden=false;return;}
            this.setStatus('Trying fallback quality…');
            this.timer=setTimeout(()=>{this.timer=null;this.start();},1000);
            return;
        }
        this.timer=setTimeout(()=>{this.timer=null;this.start();},delay);
    }
    scheduleLocalRecovery(){
        if(!this.eligible()||this.player||this.timer||this.checkingFailure||this.card.sessionState!=='unreachable')return;
        const delay=this.localRecovery.next();if(delay===null)return;
        const token=this.lifecycle.token();
        this.timer=setTimeout(async()=>{
            this.timer=null;
            const current=()=>this.lifecycle.current(token)&&sessions.get(this.card.id)===this&&this.eligible()&&!this.player;
            if(!current())return;
            this.checkingFailure=true;
            try{
                // Engine admits only a previously typed transport failure, with
                // its own retry budget and backoff. No prepare POST/cloud path.
                const r=await controlFetch('homecam/session-retry',{src:this.card.hd,automatic:'1'},{method:'POST'});
                if(!current())return;
                if(r.status!==204&&r.status!==409){this.trace('local recovery refused');return;}
                this.trace(r.status===204?'local recovery admitted':'local recovery refused');
                // 409 can also mean a prior accepted retry was cancelled after
                // the engine unblocked the key. Read registry, only dial if ready.
                const cards=await(await api('homecam/cameras')).json();
                if(!current())return;
                const card=Array.isArray(cards)?cards.find(c=>isCard(c)&&c.id===this.card.id):null;
                if(!card||!card.ready||card.sessionState!=='ready')return;
                this.card=card;this.number=diagnosticSlot(card);this.resetPlan();this.checkingFailure=false;this.start();
            }catch{if(current())this.trace('local recovery unavailable');}
            finally{if(current())this.checkingFailure=false;}
        },delay);
    }
    async recheck(){
        this.stop();this.setStatus('Checking…');
        const token=this.lifecycle.token();this.checkingFailure=true;
        const current=()=>this.lifecycle.current(token)&&sessions.get(this.card.id)===this&&this.eligible();
        try{
            if(this.card.sessionState==='unreachable'){
                const r=await controlFetch('homecam/session-retry',{src:this.card.hd},{method:'POST'});
                event('API POST homecam/session-retry '+r.status);
                if(r.status!==204&&r.status!==409)throw Error('Local retry unavailable');
            }
            if(!current())return;
            const cards=await(await api('homecam/cameras')).json();if(!current())return;
            this.checkingFailure=false;renderCards(cards);if(!this.player&&!this.timer)this.start();
            if(needsRenewal(this.card))automaticRenewal();
        }catch(e){if(current()){this.checkingFailure=false;this.setStatus('Connection unavailable',false,'Try again in a moment');this.retry.hidden=false;}}
    }
    mute(){
        this.audioWanted=false;this.stopAudio();this.setAudioLabel('Unmute');
    }
    stopAudio(){
        if(this.audioTimer!==null){clearTimeout(this.audioTimer);this.audioTimer=null;}
        const p=this.audioPlayer;this.audioPlayer=null;
        if(p){p.disposed=true;clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();p.remove();}
        if(this.player)this.player.video.muted=true;
    }
    startAudio(){
        if(!this.audioWanted||!this.player||this.audioPlayer||this.first===null)return;
        const video=this.player.video;
        // WebRTC already negotiated an audio track: use that synchronized track.
        if(video.srcObject?.getAudioTracks?.().length){
            video.muted=false;this.player.play();this.setAudioLabel('Mute');this.trace('audio embedded-rtc');return;
        }
        // MSE can have video but no usable audio. Keep the video and try a
        // receive-only WebRTC audio consumer of the SAME registered stream.
        if(!this.modes.includes('webrtc')){this.mseAudioFallback();return;}
        const p=document.createElement('homecam-video');this.audioPlayer=p;
        p.className='audio-receiver';p.mode='webrtc';p.media='audio';
        p.pcConfig={...p.pcConfig,iceServers:[]};p.background=false;p.visibilityCheck=false;p.visibilityThreshold=0;
        this.trace('audio rtc-start');
        const failed=()=>{if(this.audioPlayer===p){this.trace('audio rtc-failed');this.stopAudio();this.mseAudioFallback();}};
        p.onFailure=failed;
        this.view.append(p);
        this.setAudioLabel('Connecting audio…');
        const ready=()=>{
            if(this.audioPlayer!==p||!this.audioWanted||!p.video.srcObject?.getAudioTracks?.().length)return;
            if(this.audioTimer!==null){clearTimeout(this.audioTimer);this.audioTimer=null;}
            p.video.muted=false;p.play();this.setAudioLabel('Mute');this.trace('audio rtc-track');
        };
        p.video.addEventListener('loadeddata',ready);
        p.video.addEventListener('playing',ready);
        p.video.addEventListener('error',failed);
        const source=this.currentSource;
        if(!source){failed();return;}
        this.audioTimer=setTimeout(failed,10000);
        p.src=endpoint('ws',{src:source});
    }
    mseAudioFallback(){
        if(!this.audioWanted||!this.player)return;
        const codecs=this.player.mseCodecs||'';
        if(/mp4a|flac|opus/i.test(codecs)){
            this.player.video.muted=false;this.player.play();this.setAudioLabel('Mute');this.trace('audio mse-track');
        }else{
            this.audioWanted=false;this.setAudioLabel('Audio unavailable · Retry');this.trace('audio unavailable');
        }
    }
    toggleAudio(){
        if(this.handoff||!this.player||this.first===null)return;
        if(this.audioWanted){this.audioWanted=false;this.stopAudio();this.setAudioLabel('Unmute');this.trace('audio muted');return;}
        for(const other of sessions.values())if(other!==this){other.audioWanted=false;other.stopAudio();other.setAudioLabel('Unmute');}
        this.audioWanted=true;this.trace('audio requested');this.startAudio();
    }
    updateMotorControls(live){
        this.dpad.hidden=!this.expanded;
        for(const b of this.dpadButtons)b.disabled=!live||this.motorBusy||this.motorState!=='ready';
    }
    async checkMotor(){
        const generation=++this.motorCheck,player=this.player,source=this.currentSource;
        if(!this.expanded||!player||this.first===null)return;
        this.motorState='inactive';this.motorNotice.textContent='Checking PTZ…';this.updateMotorControls(true);
        for(let attempt=0;attempt<3;attempt++){
            if(generation!==this.motorCheck||this.player!==player||!this.expanded||!active||document.hidden)return;
            let state='unavailable';
            try{
                const r=await controlFetch('homecam/motor',{src:source});
                state=r.status===204?'ready':r.status===409?'inactive':r.status===422?'unsupported':r.status===404?'missing':'unavailable';
            }catch{}
            if(generation!==this.motorCheck||this.player!==player||!this.expanded)return;
            this.trace('motor capability '+state);
            if(state==='inactive'&&attempt<2){await sleep(500);continue;}
            this.motorState=state;
            this.motorNotice.textContent={ready:'PTZ · Experimental',inactive:'Camera not ready',unsupported:'PTZ unsupported',missing:'PTZ route unavailable',unavailable:'PTZ check failed'}[state];
            this.updateMotorControls(this.first!==null);return;
        }
    }
    async moveCamera(direction){
        if(this.handoff||!this.expanded||!active||document.hidden||this.first===null||this.motorState!=='ready'||this.motorBusy||performance.now()-this.motorLast<650)return;
        const player=this.player,source=this.currentSource;
        this.motorLast=performance.now();this.motorBusy=true;this.updateMotorControls(true);this.showControls();
        this.motorNotice.textContent='Sending…';this.trace('motor '+direction+' requested');
        try{
            const r=await controlFetch('homecam/motor',{src:source,direction},{method:'POST'});
            this.trace('motor '+direction+' '+(r.ok?'sent':'failed'));
            if(this.expanded&&this.player===player)this.motorNotice.textContent=r.ok?'Command sent':r.status===409?'Camera not ready':r.status===422?'Motor unavailable':r.status===429?'Wait a moment':'Movement failed';
        }catch{this.trace('motor '+direction+' failed');if(this.expanded&&this.player===player)this.motorNotice.textContent='Movement not confirmed';}
        finally{this.motorBusy=false;this.updateMotorControls(this.first!==null);if(this.expanded)this.showControls();}
    }
    showControls(){
        if(!this.expanded)return;
        this.node.classList.remove('controls-hidden');clearTimeout(this.controlTimer);
        this.controlTimer=setTimeout(()=>{if(this.expanded&&this.first!==null&&!this.pointers.size&&!this.motorBusy)this.node.classList.add('controls-hidden');},3500);
    }
    resetZoom(){this.zoom=1;this.panX=0;this.panY=0;this.applyZoom();}
    applyZoom(){
        this.meta.dataset.zoom=Number(this.zoom.toFixed(1))+'×';
        const v=this.player?.video;if(!v)return;
        if(!this.expanded){v.style.transform='';v.style.objectFit='';v.style.width='100%';v.style.height='100%';return;}
        const w=this.view.clientWidth,h=this.view.clientHeight;
        const b=zoomBounds(w,h,v.videoWidth,v.videoHeight,this.zoom,this.fill);
        this.panX=clampPan(this.panX,b.x);this.panY=clampPan(this.panY,b.y);
        // Size the video surface itself to the fitted/cropped aspect ratio.
        // object-fit:cover alone clips pixels before the pan transform.
        const ratio=v.videoWidth&&v.videoHeight?(this.fill?Math.max(w/v.videoWidth,h/v.videoHeight):Math.min(w/v.videoWidth,h/v.videoHeight)):0;
        v.style.width=ratio>0?(v.videoWidth*ratio)+'px':'100%';
        v.style.height=ratio>0?(v.videoHeight*ratio)+'px':'100%';
        v.style.objectFit='contain';
        v.style.transform='translate(-50%, -50%) translate('+this.panX+'px,'+this.panY+'px) scale('+this.zoom+')';
    }
    clearGestures(){
        clearTimeout(this.controlTimer);clearTimeout(this.tapTimer);this.controlTimer=this.tapTimer=null;
        this.pointers.clear();this.gesture=null;this.lastTap=0;
    }
    gestureBase(){
        const points=[...this.pointers.values()];if(!points.length){this.gesture=null;return;}
        const a=points[0],b=points[1];
        this.gesture={x:b?(a.x+b.x)/2:a.x,y:b?(a.y+b.y)/2:a.y,d:b?Math.hypot(a.x-b.x,a.y-b.y):0,zoom:this.zoom,px:this.panX,py:this.panY,moved:!!b};
    }
    pointerDown(e){
        if(!this.expanded||this.pointers.size>=2)return;
        e.preventDefault();this.view.setPointerCapture?.(e.pointerId);
        this.pointers.set(e.pointerId,{x:e.clientX,y:e.clientY});this.gestureBase();
        clearTimeout(this.controlTimer);
        if(this.pointers.size>1){clearTimeout(this.tapTimer);this.lastTap=0;}
    }
    pointerMove(e){
        if(!this.expanded||!this.pointers.has(e.pointerId)||!this.gesture)return;
        e.preventDefault();this.pointers.set(e.pointerId,{x:e.clientX,y:e.clientY});
        const [a,b]=this.pointers.values(),g=this.gesture;
        const x=b?(a.x+b.x)/2:a.x,y=b?(a.y+b.y)/2:a.y;
        if(b&&g.d>0){
            this.zoom=clampZoom(g.zoom*Math.hypot(a.x-b.x,a.y-b.y)/g.d);
            const rect=this.view.getBoundingClientRect(),cx=rect.left+rect.width/2,cy=rect.top+rect.height/2,k=this.zoom/g.zoom;
            this.panX=x-cx-(g.x-cx-g.px)*k;this.panY=y-cy-(g.y-cy-g.py)*k;g.moved=true;
        }else if(Math.hypot(x-g.x,y-g.y)>6||g.moved){
            g.moved=true;this.panX=g.px+x-g.x;this.panY=g.py+y-g.y;
        }
        this.applyZoom();
    }
    pointerEnd(e,cancelled){
        if(!this.pointers.has(e.pointerId))return;
        const moved=this.gesture?.moved||this.pointers.size>1;
        this.pointers.delete(e.pointerId);
        if(this.pointers.size){this.gestureBase();this.gesture.moved=true;return;}
        this.gesture=null;
        if(cancelled||moved){this.showControls();return;}
        const now=performance.now();
        if(this.lastTap&&now-this.lastTap<300){clearTimeout(this.tapTimer);this.lastTap=0;this.zoom=this.zoom>1?1:2;this.panX=this.panY=0;this.applyZoom();this.showControls();return;}
        this.lastTap=now;
        this.tapTimer=setTimeout(()=>{this.lastTap=0;if(!this.expanded)return;if(this.node.classList.contains('controls-hidden'))this.showControls();else if(this.first!==null){clearTimeout(this.controlTimer);this.node.classList.add('controls-hidden');}},310);
    }
    async nativeTest(){
        if(this.handoff||!this.expanded||!this.player||this.first===null||nativeTesting||cloudBusy||!this.eligible())return;
        const source=this.currentSource,started=performance.now();
        nativeTesting=true;syncPlaybackTicker();
        // Alpha42 cold native starts were faster than retained-source starts.
        // Trial a fresh, locally idle source rather than waiting for a warm GOP.
        for(const s of sessions.values())s.suspend();
        const token=this.lifecycle.token();
        this.setStatus('Switching to Native…');
        const valid=()=>nativeHandoffAllowed(active,document.hidden,page,focused===this,
            !this.player&&this.lifecycle.current(token)&&sessions.get(this.card.id)===this&&this.card.ready,nativeTesting);
        let released;
        try{released=await nativeCall('request',{method:'POST',target:'api/homecam/warm?release=all',body:''},500);}catch{}
        if(!valid()||released?.status!==204){window.homecamNativeClosed();return;}
        const states=await observeIdle(valid,[[source,'high']]);
        if(!valid()||!states.every(s=>s==='idle')){event('Native cold handoff unavailable');window.homecamNativeClosed();return;}
        event('Native cold handoff idle '+metric(performance.now()-started)+' ms');
        try{const r=await nativeCall('native-video',{source,camera:this.number});if(r.status!==200)throw Error('Native test unavailable');}
        catch{window.homecamNativeClosed();}
    }
    fullscreen(){
        if(this.expanded){exitFullscreen();return;}
        if(!this.player||this.first===null)return;
        if(focused)exitFullscreen();
        previousScroll=window.scrollY;focused=this;
        for(const other of sessions.values())if(other!==this){
            if($('runtimeHandoff').checked){if(!other.holdPeer())other.suspend();}
            else other.warmSuspend();
        }
        document.body.classList.add('focus-mode');this.setExpanded(true);
        nativeCall('fullscreen',{enabled:true}).catch(()=>{});
    }
    dispose(){
        if(focused===this){focused=null;document.body.classList.remove('focus-mode');nativeCall('fullscreen',{enabled:false}).catch(()=>{});}
        this.clearGestures();this.stop('dispose');this.node.remove();
    }
}
function exitFullscreen(){
    if(!focused)return false;
    const session=focused;focused=null;document.body.classList.remove('focus-mode');
    session.setExpanded(false);
    for(const other of sessions.values())if(other!==session&&other.eligible()){
        other.resumePeer().catch(()=>{if(other.eligible()&&!focused){other.stop('switch');other.start();}});
        other.start();
    }
    nativeCall('fullscreen',{enabled:false}).catch(()=>{});
    window.scrollTo(0,previousScroll);
    return true;
}
window.homecamBack=()=>{if(exitFullscreen())return true;if(page==='settings'){showPage('home');return true;}return false;};
window.homecamNativeClosed=()=>{nativeTesting=false;releaseWarm();syncPlaybackTicker();for(const s of sessions.values())if(s.eligible())s.start();};
window.addEventListener('resize',()=>{if(focused)focused.applyZoom();});
function publishCameraOrder(force=false){
    const order='Camera order'+[...sessions.values()].slice(0,16).map(s=>' C'+s.number).join('');
    if(force||order!==lastCameraOrder){lastCameraOrder=order;return event(order);}
    return Promise.resolve();
}
function renderCards(cards){
    if(!Array.isArray(cards))throw new Error('Invalid camera registry');
    const safe=cards.filter(isCard), ids=new Set(safe.map(c=>c.id));
    for(const [id,session] of sessions)if(!ids.has(id)){session.dispose();sessions.delete(id);}
    for(const card of safe){
        let session=sessions.get(card.id);
        if(!session){session=new CameraSession(card);sessions.set(card.id,session);$('cameras').append(session.node);session.start();}
        else session.update(card);
    }
    publishCameraOrder();
    syncPlaybackTicker();
    $('empty').hidden=safe.length>0;
    $('emptyMessage').textContent='No cameras found yet. Sign in to sync your Xiaomi cameras.';
    $('add').hidden=false;$('reload').hidden=true;
    updateHomeStatus();
    $('devices').replaceChildren(...(safe.length?safe.map(card=>{
        const row=el('div','deviceRow'),info=el('div');info.append(el('strong',null,card.name),el('p','muted',card.model||'Xiaomi camera'));
        row.append(info,el('span','deviceStatus'+(card.ready?' ready':''),card.ready?'Prepared':card.sessionState==='unreachable'?'Unavailable':'Connecting'));return row;
    }):[el('p','muted','No cameras registered yet.')]));

}
let refreshing=false;
async function refreshCards(){
    if(refreshing)return;refreshing=true;
    try{renderCards(await(await api('homecam/cameras')).json());window.homecamReady=true;if(sessions.size)automaticRenewal();else if(!onboardingAttempted)resumeOnboarding();return true;}
    catch(e){$('connection').classList.remove('is-live');$('connection').textContent='Unavailable';$('empty').hidden=false;$('emptyMessage').textContent=e.message;$('reload').hidden=false;return false;}
    finally{refreshing=false;}
}


 // Benchmark-only consumers. No fallback, automatic recovery, PTZ or audio.
 // Only explicit foreground testing permits two profiles of one camera.
let benchmarkRun=null;
function benchmarkLog(message){return nativeCall('event',{event:'Benchmark '+message}).catch(()=>{});}
function benchActive(run){return benchmarkRun===run&&!run.cancelled&&active&&!document.hidden&&page==='settings';}
function closeBenchPlayer(item){
    if(item.closed)return;item.closed=true;
    const p=item.player;p.disposed=true;
    if(item.callback&&p.video.cancelVideoFrameCallback)p.video.cancelVideoFrameCallback(item.callback);
    clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();item.node.remove();
}
function cancelBenchmark(reason='unknown'){
    const run=benchmarkRun;if(!run||run.cancelled)return;
    run.cancelReason=benchmarkCancelReason(reason);run.cancelled=true;
    for(const item of run.players)closeBenchPlayer(item);
    if(run.nativePending)nativeCall('native-benchmark-stop').catch(()=>{});
}
window.homecamCancelBenchmark=reason=>cancelBenchmark(reason);
function startBenchPlayer(run,source,mode,profile){
    const node=el('div','view'),p=document.createElement('homecam-video');
    const item={node,player:p,source,mode,profile,started:performance.now(),first:null,last:null,frames:0,failed:false,closed:false,callback:0};
    run.players.push(item);p.mode=mode;p.media='video';p.pcConfig={...p.pcConfig,iceServers:[]};p.background=false;p.visibilityCheck=false;p.visibilityThreshold=0;
    p.onFailure=()=>{item.failed=true;};
    node.append(p);$('benchmarkViews').append(node);
    const v=p.video;
    const frame=()=>{
        if(item.closed||!benchActive(run))return;
        if(v.videoWidth>0&&v.videoHeight>0){const now=performance.now();if(item.first===null)item.first=now;item.last=now;item.frames++;}
        if(v.requestVideoFrameCallback)item.callback=v.requestVideoFrameCallback(frame);
    };
    if(v.requestVideoFrameCallback)item.callback=v.requestVideoFrameCallback(frame);
    else v.addEventListener('playing',frame);
    v.addEventListener('error',()=>{item.failed=true;});
    p.src=endpoint('ws',{src:source});return item;
}
function benchCounter(item){
    const v=item.player.video;
    const q=v.getVideoPlaybackQuality?.();
    const total=q?.totalVideoFrames,dropped=q?.droppedVideoFrames;
    return {frames:item.frames,total:Number.isFinite(total)?total:null,dropped:Number.isFinite(dropped)?dropped:null,time:v.currentTime};
}
async function benchFirst(run,item,budget=6000){
    const deadline=item.started+budget;
    while(benchActive(run)&&!item.failed&&item.first===null&&performance.now()<deadline)await sleep(100);
    return item.first!==null&&item.first<=deadline&&!item.failed&&benchActive(run);
}
async function benchMemory(run,camera,phase){
    if(!benchActive(run))return;
    let host=-1,heap=-1,pss=-1,rss=-1;
    const memory=v=>Number.isFinite(v)&&v>0&&v<=99999999?metric(v):-1;
    try{const r=await nativeCall('benchmark-memory',{},2500);if(r.status===200){const m=JSON.parse(r.body);host=memory(m.hostPssKiB);heap=memory(m.goHeapKiB);pss=memory(m.enginePssKiB);rss=memory(m.engineRssKiB);}}catch{}
    if(benchActive(run))await benchmarkLog('C'+camera+' '+phase+' memory hostPssKiB '+host+' goHeapKiB '+heap+' enginePssKiB '+pss+' engineRssKiB '+rss);
}
// Bounded local observation only. No new producer, cloud request or retry.
// An idle snapshot is not an acknowledgement from the physical camera.
async function observeIdle(valid,sources){
    if(!valid())return sources.map(()=> 'unknown');
    const deadline=performance.now()+1500;
    let states=sources.map(()=> 'unknown');
    do{
        const remaining=deadline-performance.now();
        if(remaining<=0||!valid())break;
        states=await Promise.all(sources.map(async ([source])=>{
            try{
                const q=new URLSearchParams({src:source,view:'state'});
                const r=await nativeCall('request',{method:'GET',target:'api/homecam/protocol?'+q,body:''},Math.max(1,Math.min(500,remaining)));
                if(r.status===200){const state=JSON.parse(r.body).state;if(['idle','busy','retained','unknown'].includes(state))return state;}
            }catch{}
            return 'unknown';
        }));
        if(!valid())return sources.map(()=> 'unknown');
        if(states.every(s=>s==='idle')||states.includes('unknown'))break;
        await sleep(100);
    }while(performance.now()<deadline);
    return states;
}
async function benchReleased(run,camera,phase,sources){
    if(!benchActive(run))return false;
    const started=performance.now(),states=await observeIdle(()=>benchActive(run),sources);
    if(!benchActive(run))return false;
    const elapsed=metric(performance.now()-started);
    for(let i=0;i<sources.length;i++)await benchmarkLog('C'+camera+' '+phase+' cleanup '+profileName(sources[i][0])+' '+states[i]+' '+elapsed+' ms');
    return states.every(s=>s==='idle');
}
async function benchEnergy(run){
    if(!benchActive(run))return null;
    try{const r=await nativeCall('benchmark-energy',{},1000);if(r.status===200)return JSON.parse(r.body);}catch{}
    return null;
}
// Benchmark-only transition: the candidate must already have a recent
// decoded frame at the exact requested profile before the old consumer
// closes. Verify that the survivor advances after local release.
function benchHandoffReady(item){
    const v=item.player.video;
    return handoffFrameReady(item.profile,v.videoWidth,v.videoHeight,item.first===null?-1:performance.now()-item.last,
        item.failed||item.closed,!!v.requestVideoFrameCallback);
}
async function verifyBenchHandoff(run,camera,old,next,direction){
    if(!benchActive(run))return false;
    const elapsed=next.first===null?-1:metric(next.first-next.started);
    if(elapsed<0||elapsed>3000||!benchHandoffReady(old)||!benchHandoffReady(next)){
        await benchmarkLog('C'+camera+' handoff '+direction+' failed firstMs '+elapsed);
        return false;
    }
    closeBenchPlayer(old);
    if(!await benchReleased(run,camera,'handoff',[[old.source,old.profile]])){
        if(benchActive(run))run.cleanupFailed=true;
        return false;
    }
    const frames=next.frames;
    const deadline=performance.now()+500;
    while(benchActive(run)&&!next.failed&&next.frames<=frames&&performance.now()<deadline)await sleep(50);
    if(!benchActive(run))return false;
    const pass=next.frames>frames&&benchHandoffReady(next);
    await benchmarkLog('C'+camera+' handoff '+direction+' '+(pass?'pass':'failed')+' firstMs '+elapsed);
    return pass;
}
async function benchmarkPhase(run,session,phase,sources,mode){
    const camera=session.number,items=[];
    let passed=true;
    $('benchmarkStatus').textContent='Camera '+camera+' · '+phase+' · testing local video';
    try{
        for(const [source,profile] of sources){
            if(!benchActive(run))return;
            const item=startBenchPlayer(run,source,mode,profile);items.push(item);
            // Establish SD before the overlap dial; one same-camera dial at a time.
            if(!await benchFirst(run,item)){passed=false;break;}
        }
        if(!benchActive(run))return;
        const energyBefore=phase==='high'?await benchEnergy(run):null;
        if(!benchActive(run))return;
        const sampleMs=benchmarkSampleMs(run.sustained,phase);
        const before=items.map(benchCounter),started=performance.now();
        await benchMemory(run,camera,phase);
        const bufferSamples=[];
        let nextBuffer=0;
        while(passed&&benchActive(run)&&performance.now()-started<sampleMs&&!items.some(i=>i.failed)){
            const now=performance.now();
            if(phase==='high'&&now>=nextBuffer&&items[0]){
                const v=items[0].player.video,b=bufferedAheadMs(v.buffered,v.currentTime);
                if(b>=0&&bufferSamples.length<24)bufferSamples.push(b);
                nextBuffer=now+1000;
            }
            await sleep(100);
        }
        if(!benchActive(run))return;
        const elapsed=Math.max(1,performance.now()-started);
        for(let i=0;i<items.length;i++){
            const item=items[i],v=item.player.video,after=benchCounter(item),prev=before[i];
            const counted=prev.total!==null&&after.total!==null&&prev.dropped!==null&&after.dropped!==null;
            const delta=counted?frameDelta(after.total,after.dropped,prev.total,prev.dropped,elapsed):null;
            const frames=v.requestVideoFrameCallback?Math.max(0,after.frames-prev.frames):delta?delta.frames-delta.dropped:0;
            const stalled=v.requestVideoFrameCallback?item.last===null||performance.now()-item.last>1500:!(after.time>prev.time);
            const outcome=benchmarkOutcome(item.profile,v.videoWidth,v.videoHeight,frames,stalled,item.failed||item.first===null||elapsed<sampleMs-500);
            if(outcome!=='pass')passed=false;
            await benchmarkLog('C'+camera+' '+phase+' '+item.profile+' '+profileName(item.source)+' '+mode+' '+outcome+' '+metric(v.videoWidth)+'x'+metric(v.videoHeight)+' firstMs '+(item.first===null?-1:metric(item.first-item.started))+' sampleMs '+metric(elapsed)+' frames '+metric(frames)+' fps '+metric(frames*1000/elapsed)+' dropped '+(delta?metric(delta.dropped):-1));
        }
        if(phase==='high'&&benchActive(run)){
            const b=bufferSamples.slice().sort((a,c)=>a-c),peak=items[0]?.player.homecamMsePeak;
            await benchmarkLog('C'+camera+' high buffer samples '+b.length+' medianMs '+(b.length?metric((b[Math.floor((b.length-1)/2)]+b[Math.floor(b.length/2)])/2):-1)+' maxMs '+(b.length?b[b.length-1]:-1)+' pendingPeakBytes '+(Number.isFinite(peak)?metric(peak):-1));
            const energy=energyDelta(energyBefore,await benchEnergy(run));
            if(benchActive(run))await benchmarkLog('C'+camera+' high energy hostCpuMs '+energy.cpu+' thermal '+energy.before+' to '+energy.after);
        }
        if(items.length<sources.length){await benchmarkLog('C'+camera+' '+phase+' skipped');passed=false;}
        if(phase==='overlap'&&mode==='mse'&&passed&&items.length===2&&benchActive(run)){
            const [sd,high]=items;
            $('benchmarkStatus').textContent='Camera '+camera+' · SD ↔ 2K handoff verification';
            const up=await verifyBenchHandoff(run,camera,sd,high,'sd-to-3');
            if(up&&benchActive(run)&&!run.cleanupFailed){
                const candidate=startBenchPlayer(run,sd.source,mode,'sd');items.push(candidate);
                if(await benchFirst(run,candidate,3000))await verifyBenchHandoff(run,camera,high,candidate,'3-to-sd');
                else if(benchActive(run))await benchmarkLog('C'+camera+' handoff 3-to-sd failed firstMs '+(candidate.first===null?-1:metric(candidate.first-candidate.started)));
            }else if(benchActive(run))await benchmarkLog('C'+camera+' handoff 3-to-sd skipped');
        }
        return passed;
    }finally{
        for(const item of items)closeBenchPlayer(item);
        run.players=run.players.filter(i=>!i.closed);
        if(benchActive(run)&&items.length&&!await benchReleased(run,camera,phase,[...new Map(items.map(i=>[i.source,[i.source,i.profile]])).values()]))run.cleanupFailed=true;
    }
}
async function benchmarkNative(run,session,source){
    if(!benchActive(run))return;
    const camera=session.number;
    $('benchmarkStatus').textContent='Camera '+camera+' · native 2K';
    run.nativePending=true;
    try{
        const sampleMs=benchmarkSampleMs(run.sustained,'native');
        const reply=await nativeCall('native-benchmark',{source,camera,sampleMs},sampleMs+18000);
        const result=nativeBenchmarkResult(reply.status,reply.body);
        if(result==='cancelled'){cancelBenchmark('native');return;}
        if(!benchActive(run))return;
        await benchmarkLog('C'+camera+' native result '+result);
    }catch{
        // Unknown request outcome: cancel and stop the entire run rather than
        // admitting another decoder while the native consumer might exist.
        run.cleanupFailed=true;
        await nativeCall('native-benchmark-stop',{},2000).catch(()=>{});
        if(benchActive(run))await benchmarkLog('C'+camera+' native result unavailable');
    }finally{
        run.nativePending=false;
        if(benchActive(run)&&!await benchReleased(run,camera,'native',[[source,'high']]))run.cleanupFailed=true;
    }
}
async function runBenchmark(){
    if(benchmarkRun)return;
    if(cloudBusy||nativeTesting||!active||document.hidden||page!=='settings'){$('benchmarkStatus').textContent='Another operation is active; start the benchmark when it finishes.';return;}
    const run={players:[],cancelled:false,cleanupFailed:false,nativePending:false,sustained:$('sustainedBenchmark').checked===true};benchmarkRun=run;cloudBusy=true;
    $('benchmark').disabled=true;$('benchmarkStop').hidden=false;
    let outcome='complete';
    try{
        await benchmarkLog('begin');
        const release=await releaseWarm();
        if(!benchActive(run))return;
        if(!release?.ok){outcome='unavailable';return;}
        // Read only the registry; never invoke prepare, even if credentials are missing.
        const cards=await(await api('homecam/cameras')).json();
        const selected=cards.filter(isCard).map(card=>({card,session:sessions.get(card.id),sources:benchmarkProfiles(card)})).filter(x=>x.session&&x.sources.length===2).slice(0,2);
        if(!selected.length){outcome='unavailable';return;}
        const mode=playableModes()[0];if(!mode){outcome='unavailable';return;}
        for(const {session,sources:[sd,high]} of selected){
            if(!benchActive(run))break;
            if(!await benchReleased(run,session.number,'preflight',[[sd,'sd'],[high,'high']])){run.cleanupFailed=true;break;}
            await benchMemory(run,session.number,'idle');
            const sdOK=await benchmarkPhase(run,session,'sd',[[sd,'sd']],mode);
            if(!benchActive(run)||run.cleanupFailed)break;
            if(!sdOK){await benchmarkLog('C'+session.number+' high skipped');await benchmarkLog('C'+session.number+' overlap skipped');await benchmarkLog('C'+session.number+' native skipped');continue;}
            await sleep(200);
            if(!benchActive(run))break;
            const highOK=await benchmarkPhase(run,session,'high',[[high,'high']],mode);
            if(!benchActive(run)||run.cleanupFailed)break;
            if(!highOK){await benchmarkLog('C'+session.number+' overlap skipped');await benchmarkLog('C'+session.number+' native skipped');continue;}
            await sleep(200);
            if(!benchActive(run))break;
            await benchmarkPhase(run,session,'overlap',[[sd,'sd'],[high,'high']],mode);
            if(!benchActive(run)||run.cleanupFailed)break;
            // Start from locally idle aliases, no retained warm producer,
            // no manual fullscreen navigation or overlapping native decoder.
            await sleep(200);
            if(!benchActive(run))break;
            await benchmarkNative(run,session,high);
            if(run.cleanupFailed)break;
        }
        if(run.cleanupFailed)outcome='unavailable';
    }catch{outcome='unavailable';}
    finally{
        for(const item of run.players)closeBenchPlayer(item);
        if(run.nativePending)await nativeCall('native-benchmark-stop',{},2000).catch(()=>{});
        if(run.cancelled||!benchActive(run)){
            outcome='cancelled';
            await benchmarkLog('cancel reason '+benchmarkCancelReason(run.cancelReason));
        }
        await benchmarkLog(outcome);
        benchmarkRun=null;cloudBusy=false;$('benchmark').disabled=false;$('benchmarkStop').hidden=true;
        $('benchmarkStatus').textContent=outcome==='complete'?'Benchmark finished. Open the performance report to copy the measured results.':outcome==='cancelled'?'Benchmark stopped. Partial results are in the report.':run.cleanupFailed?'Benchmark stopped: local producer cleanup not confirmed. Partial results are in the report.':'No prepared camera or local benchmark unavailable. Try normal viewing first.';
    }
}
function releaseWarm(){return controlFetch('homecam/warm',{release:'all'},{method:'POST'}).catch(()=>null);}
function showPage(next){
    if(next!=='home'&&next!=='settings')return;
    if(next!=='settings')cancelBenchmark('navigation');
    // Change eligibility before exiting fullscreen so hidden feeds never restart.
    page=next;document.body.classList.toggle('settings-mode',next==='settings');document.querySelector('.wordmark').textContent=next==='settings'?'Settings':'MiCamGo2RTC';
    if(focused&&next!=='home')exitFullscreen();
    if(next!=='home')releaseWarm();
    syncPlaybackTicker();$('home').hidden=next!=='home';$('setup').hidden=next!=='settings';
    $('settings').hidden=next==='settings';$('backHome').hidden=next==='home';$('brandmark').hidden=next==='settings';
    $('intro').hidden=!firstLogin;
    for(const s of sessions.values()) {if(s.eligible())s.start();else s.suspend();}
    window.scrollTo(0,0);
}
async function refreshAccounts(){
    if(loadingAccounts)return [];loadingAccounts=true;
    try{
        const ids=await(await api('xiaomi')).json();
        $('accounts').replaceChildren(...ids.map((id,i)=>new Option('Saved account '+(i+1),id)));
        $('login').hidden=ids.length>0;$('signedIn').hidden=ids.length===0;$('discover').hidden=ids.length===0;$('sync').hidden=ids.length===0;accountsLoaded=true;
        firstLogin=ids.length===0;
        return ids;
    }catch(e){setupStatus(e.message);return [];}
    finally{loadingAccounts=false;}
}
async function openSetup(){
    showPage('settings');
    if(!accountsLoaded)await refreshAccounts();
    try{await getPrefs();$('region').value=prefs.region;$('auto').checked=firstLogin||prefs.auto;}catch{}
    $('intro').hidden=!firstLogin;
}
async function resumeOnboarding(){
    if(onboardingAttempted)return;onboardingAttempted=true;
    await openSetup();
    if(!firstLogin&&prefs.auto&&prefs.wifi&&!cloudBusy&&active&&!document.hidden){
        cloudBusy=true;
        try{await syncAll();}
        catch(e){setupStatus(e.message);}
        finally{cloudBusy=false;}
    }
}
for(const input of document.querySelectorAll('input[name="appearance"]'))input.addEventListener('change',saveAppearance);$('oledBlack').addEventListener('change',saveAppearance);
$('settings').onclick=openSetup;
$('backHome').onclick=()=>showPage('home');
$('add').onclick=openSetup;
$('reload').onclick=()=>{if(window.homecamReady)refreshCards();else {bootAttempts=0;window.homecamStart();}};
$('diagnostics').onclick=async()=>{await publishCameraOrder(true);nativeCall('diagnostics').catch(()=>{});};
$('benchmark').onclick=runBenchmark;$('benchmarkStop').onclick=()=>cancelBenchmark('user');
$('updates').onclick=()=>nativeCall('updates').catch(()=>{});
$('verbose').onchange=()=>{verbosePlayback=$('verbose').checked;nativeCall('verbose',{enabled:verbosePlayback}).catch(()=>{});getProtocolDebug(verbosePlayback);};
$('region').onchange=()=>getPrefs(true).catch(()=>{});
$('auto').onchange=()=>getPrefs(true).then(()=>automaticRenewal()).catch(()=>{});
$('reauth').onclick=()=>{$('login').hidden=false;$('login').elements.username.focus();};

// No countdown on successful operations. A blocked guard returns immediately;
// the app never schedules another cloud request in response to that block.
async function prepareOne(session,automatic=false,manual=false){
    try{
        const status=await(await api('homecam/prepare',{src:session.card.hd})).json();
        if(status.ready||!['missing','expired','rejected','auth-unknown'].includes(status.sessionState)){
            renderCards(await(await api('homecam/cameras')).json());return;
        }
        if(status.busy)throw Error('Another Xiaomi request or verification is in progress.');
        if(status.security||!Number.isFinite(Number(status.retryAfter))||Number(status.retryAfter)>0){
            sessionToast('paused');throw Error('Xiaomi requests paused for account protection.');
        }
        if(automatic){await getPrefs();if(!prefs.auto||!prefs.wifi)throw Error('Connection requires your consent and validated Wi-Fi.');}
        if(!active||document.hidden)throw Error('Continue when the app is open.');
        session.stop();session.setStatus('Connecting…',false,'Establishing local connection');
        const renewalMode=manual?'manual':automatic?'automatic':'setup';
        event('Session renewal C'+session.number+' '+renewalMode+' requested');
        const r=await controlFetch('homecam/prepare',{src:session.card.hd},{method:'POST'});
        event('Session renewal C'+session.number+' '+renewalMode+' '+(r.ok?'success':'failed'));
        event('API POST homecam/prepare '+r.status);
        if(!r.ok){if(r.status===423||r.status===429)sessionToast('paused');throw Error(cloudError(r)||'Connection unavailable.');}
        renderCards(await(await api('homecam/cameras')).json());
    }catch(e){session.setStatus('Connection unavailable',false,e.message);throw e;}
}
// A failure-only, explicitly selected cloud request. No discovery or forced
// refresh of a healthy key; prepareOne and the engine recheck current status.
async function restoreConnection(session){
    if(cloudBusy||!session.eligible()||session.player||sessions.get(session.card.id)!==session||!canRestoreConnection(session.card))return;
    cloudBusy=true;session.retry.disabled=true;session.retry.hidden=true;
    renewalAttempts.add(session.card.id);
    try{await prepareOne(session,false,true);setupStatus('');}
    catch(e){setupStatus(e.message);}
    finally{
        cloudBusy=false;session.retry.disabled=false;
        if(sessions.get(session.card.id)===session&&session.eligible()&&!session.player&&canRestoreConnection(session.card)){
            session.retry.textContent='Restore via Xiaomi';session.retry.hidden=false;
        }
    }
}
async function renewAll(automatic=false){
    const attempted=renewalPass(automatic,renewalAttempts);
    for(let n=0;n<8;n++){
        if(!active||document.hidden)break;
        const card=nextRenewal([...sessions.values()].map(s=>s.card),attempted);
        if(!card)break;
        const session=sessions.get(card.id);
        if(automatic){await getPrefs();if(!prefs.auto||!prefs.wifi)break;}
        attempted.add(session.card.id);renewalAttempts.add(session.card.id);
        try{await prepareOne(session,automatic);}
        catch(e){
            // A guard block is account-wide; do not leave other pending cards spinning.
            if(active&&!document.hidden)for(const other of sessions.values())if(other!==session&&needsRenewal(other.card))other.setStatus('Connection unavailable',false,e.message);
            throw e;
        }
    }
}
async function automaticRenewal(){
    if(cloudBusy||!active||document.hidden||![...sessions.values()].some(s=>needsRenewal(s.card)&&!renewalAttempts.has(s.card.id)))return;
    try{await getPrefs();}catch{return;}
    if(cloudBusy||!active||document.hidden)return;
    if(!prefs.auto||!prefs.wifi){for(const s of sessions.values())if(s.eligible()&&canRestoreConnection(s.card)&&!s.player){s.setStatus('Connection unavailable',false,'Restore via Xiaomi, or enable automatic connections on Wi-Fi.');s.retry.textContent='Restore via Xiaomi';s.retry.hidden=false;}return;}
    cloudBusy=true;
    try{await renewAll(true);setupStatus('');}
    catch(e){setupStatus(e.message);}
    finally{cloudBusy=false;}
}
async function syncAll(){
    if(!active||document.hidden)throw new Error('Continue when the app is open.');
    const account=$('accounts').value;
    if(!account)throw new Error('Sign in first.');
    setupStatus('Finding your cameras…');
    const data=await(await api('xiaomi',{id:account,region:$('region').value})).json();
    let saved=0, skipped=0;
    for(const camera of (data.sources||[]).slice(0,64)){
        if(!active||document.hidden)break;
        try{
            const body=new URLSearchParams({source:camera.url,name:camera.name||'Camera'});
            const r=await controlFetch('homecam/cameras',{},{method:'POST',body});
            if(!r.ok){skipped++;continue;}
            renderCards(await r.json());saved++;
        }catch{skipped++;}
    }
    if(!saved&&!sessions.size)throw new Error('No compatible cameras with a local address found. Check region and Wi-Fi.');
    firstLogin=false;showPage('home');
    setupStatus(saved+' cameras synced'+(skipped?' · '+skipped+' unavailable':''));
    await renewAll();
    setupStatus('');
}
async function syncRequested(){
    if(cloudBusy)return;cloudBusy=true;
    try{await getPrefs(true);if(!accountsLoaded)await refreshAccounts();await syncAll();}
    catch(e){setupStatus(e.message);if(!sessions.size)showPage('settings');}
    finally{cloudBusy=false;}
}
$('sync').onclick=syncRequested;
$('discover').onsubmit=e=>{e.preventDefault();syncRequested();};
async function auth(form){
    if(cloudBusy)return;cloudBusy=true;
    try{
        await getPrefs(true);
        setupStatus('Signing in to Xiaomi…');
        const r=await controlFetch('xiaomi',{},{method:'POST',body:form});
        if(r.status===401){
            const data=await r.json();challengeType=data.captcha?'captcha':'verify';
            $('challenge').hidden=false;$('captcha').hidden=!data.captcha;
            if(data.captcha)$('captcha').src='data:image/jpeg;base64,'+data.captcha;
            $('hint').textContent=data.captcha?'Enter CAPTCHA':'Enter verification code';
            setupStatus('Verification required');return;
        }
        if(!r.ok)throw new Error(cloudError(r)||'Sign-in failed. Do not repeatedly retry.');
        $('challenge').hidden=true;$('login').reset();await refreshAccounts();firstLogin=false;
        await syncAll();
    }catch(e){setupStatus(e.message);if(!sessions.size)showPage('settings');}
    finally{cloudBusy=false;}
}
$('login').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams(new FormData(e.target));e.target.elements.password.value='';auth(data);};
$('challenge').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams([[challengeType,$('code').value]]);$('code').value='';auth(data);};
function setActive(value){
    const next=!!value&&!document.hidden;
    if(active===next)return;active=next;if(!active)cancelBenchmark(document.hidden?'hidden':'background');syncPlaybackTicker();
    for(const session of sessions.values()){
        session.mute();session.stop('pause');session.policy.reset();
        if(active)session.start();else session.setStatus('Paused');
    }
    if(!active)releaseWarm();
    if(active&&window.homecamReady){renewalAttempts.clear();refreshCards();}
}
let hostActive=true;
window.homecamSetActive=value=>{hostActive=!!value;setActive(hostActive);};
document.addEventListener('visibilitychange',()=>setActive(hostActive));
window.addEventListener('pagehide',()=>{cancelBenchmark('navigation');setActive(false);for(const session of sessions.values())session.stop();});
let bootAttempts=0, bootBusy=false;
window.homecamStart=async()=>{
    if(window.homecamReady||bootBusy||bootAttempts>=3)return;
    bootAttempts++;bootBusy=true;
    try{
        const r=await nativeCall('bootstrap',{},6000);
        if(r.status!==200)throw Error('Local bootstrap unavailable');
        const data=JSON.parse(r.body);
        if(!/^[0-9a-f]{64}$/.test(data.ticket)||!Array.isArray(data.cards))throw Error('Invalid local bootstrap');
        mediaTicket=data.ticket;startupHints=data.hints||{};
        prefs=data.prefs||prefs;applyAppearance(prefs);verbosePlayback=prefs.verbose===true;$('verbose').checked=verbosePlayback;
        protocolDebug=data.protocolDebug===true;$('verbose').checked=verbosePlayback||protocolDebug;
        hostActive=data.foreground===true;setActive(hostActive);
        renderCards(data.cards);window.homecamReady=true;
        nativeCall('dashboard-ready').catch(()=>{});
        if(active&&!document.hidden){if(sessions.size)automaticRenewal();else if(!onboardingAttempted)resumeOnboarding();}
    }catch{
        $('connection').classList.remove('is-live');$('connection').textContent='Unavailable';$('empty').hidden=false;
        $('emptyMessage').textContent='Local connection unavailable';$('reload').hidden=false;
        if(bootAttempts<3)setTimeout(()=>window.homecamStart(),250*bootAttempts);
    }finally{bootBusy=false;}
};
// All modules and DOM references are initialized; native onPageFinished is an idempotent fallback.
window.homecamStart();
