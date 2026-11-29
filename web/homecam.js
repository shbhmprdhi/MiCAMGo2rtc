import {VideoRTC} from './video-rtc.js';
import {PlaybackPolicy,playableModes,isCard,cameraCandidates,viewingPlan,zoomBounds,clampZoom,clampPan,livePlaybackRate,shouldPlay,frameDelta} from './session-policy.js';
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
function updateHomeStatus(){const allLive=sessions.size>0&&[...sessions.values()].every(s=>s.first!=null);$('homeStatus').hidden=allLive||!$('homeStatus').textContent;}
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
    const msg=await nativeCall('request',{method,target:'api/'+name+(query?'?'+query:''),body:options.body?.toString()||''},cloud?95000:name==='homecam/rdt-test'?90000:6000);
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
const renewalAttempts=new Set();let priorityCamera=null;
const sessionToast=status=>nativeCall("session-toast",{status}).catch(()=>{});
const needsRenewal=card=>!card.ready&&["missing","expired","rejected"].includes(card.sessionState||"missing");
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function getPrefs(save=false){const r=await nativeCall("onboarding",save?{save:true,region:$('region').value,auto:$('auto').checked}:{});prefs=JSON.parse(r.body);verbosePlayback=prefs.verbose===true;$('verbose').checked=verbosePlayback;return prefs;}
const sessions=new Map();
let rdtBusy=false;
let protocolDebug=false;
async function getProtocolDebug(enabled){
    try{const r=await nativeCall("protocol-debug",typeof enabled==="boolean"?{enabled}:{});if(r.status!==200)return;
        const was=protocolDebug;protocolDebug=JSON.parse(r.body).enabled===true;$('protocolDebug').checked=protocolDebug;
        if(protocolDebug&&!was)for(const s of sessions.values())if(s.first!==null&&s.player)s.sampleProtocol();
    }catch{}
}
let nativeTesting=false;
let focused=null, previousScroll=0, nextCameraNumber=0, verbosePlayback=false;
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
    homecamLiveRate(gap){return livePlaybackRate(gap,this.relaxedBuffer===true);}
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
        this.number=++nextCameraNumber;this.card=card;this.modes=playableModes();this.policy=new PlaybackPolicy(this.modes);
        this.expanded=false;this.audioWanted=false;this.audioPlayer=null;this.audioTimer=null;
        this.zoom=1;this.panX=0;this.panY=0;this.fill=false;this.pointers=new Map();this.gesture=null;this.controlTimer=null;this.tapTimer=null;this.lastTap=0;
        this.hints=[null,null];this.plans=[viewingPlan(card,this.modes,false),viewingPlan(card,this.modes,true)];this.plan=this.plans[0];
        this.hintsLoaded=false;this.hintsLoading=false;
        this.player=null;this.timer=null;this.frameId=0;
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
        const meta=el('div','meta'),row=el('div','row between');this.title=el('span','name',card.name);this.state=el('span','state','Connecting');
        this.state.setAttribute('role','status');row.append(this.title,this.state);
        this.stats=el('div','stats');const actions=el('div','actions');
        this.prepare=el('button','primary','Restore connection');this.prepare.onclick=()=>prepareCamera(this);
        this.retry=el('button',null,'Retry');this.retry.onclick=()=>{this.resetPlan();this.recheck();};
        this.audio=el('button','audio-toggle','Unmute');this.audio.onclick=()=>{this.toggleAudio();if(this.expanded)this.showControls();};
        this.full=el('button','expand-control','Fullscreen');this.full.onclick=()=>this.fullscreen();
        this.fitButton=el('button',null,'Fill');this.fitButton.hidden=true;this.fitButton.onclick=()=>{this.fill=!this.fill;this.fitButton.textContent=this.fill?'Fit':'Fill';this.resetZoom();this.showControls();};
        this.resetButton=el('button',null,'Reset zoom');this.resetButton.hidden=true;this.resetButton.onclick=()=>{this.resetZoom();this.showControls();};
        this.nativeButton=el('button',null,'Native test');this.nativeButton.hidden=true;this.nativeButton.onclick=()=>this.nativeTest();
        actions.append(this.prepare,this.retry,this.audio,this.fitButton,this.resetButton,this.nativeButton,this.full);const bottom=el('div','row between');bottom.append(this.stats,actions);meta.append(row,bottom);this.node.append(this.view,meta);
        this.view.setAttribute('role','button');this.view.setAttribute('tabindex','0');this.view.setAttribute('aria-label','Open '+card.name+' fullscreen');
        this.view.onclick=()=>{if(!this.expanded)this.fullscreen();};
        this.view.addEventListener('keydown',e=>{if(!this.expanded&&(e.key==='Enter'||e.key===' ')){e.preventDefault();this.fullscreen();}});
        this.view.addEventListener('pointerdown',e=>this.pointerDown(e));
        this.view.addEventListener('pointermove',e=>this.pointerMove(e));
        this.view.addEventListener('pointerup',e=>this.pointerEnd(e,false));
        this.view.addEventListener('pointercancel',e=>this.pointerEnd(e,true));
        meta.addEventListener('pointerdown',()=>{if(this.expanded)this.showControls();});
        this.prepare.hidden=this.retry.hidden=this.audio.hidden=this.full.hidden=true;
    }
    trace(message){event("Playback C"+this.number+" "+(this.expanded?"full":"home")+" "+message);}
    setStatus(text,live=false,overlay=text){
        this.state.textContent=text;this.state.classList.toggle('live',live);
        this.overlay.textContent=overlay;this.overlay.hidden=live;this.overlay.classList.toggle('offline',/unavailable|paused|restore|offline/i.test(text+' '+overlay));
        this.audio.hidden=!live;this.full.hidden=!live&&!this.expanded;
        this.updateMotorControls(live);
        if(this.expanded&&!live)this.showControls();
        if(this.expanded&&live)this.showControls();
        updateHomeStatus();
    }
    async loadHints(){
        if(this.hintsLoaded||this.hintsLoading)return;
        this.hintsLoading=true;
        await Promise.all(['home','full'].map(async(slot,i)=>{try{const r=await nativeCall('playback-hint',{camera:this.card.id,slot},800);if(r.status===200)this.hints[i]=JSON.parse(r.body);}catch{}}));
        this.hintsLoading=false;this.hintsLoaded=true;this.resetPlan();this.start();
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
        for(const s of sessions.values())s.mute();
        this.stop("switch");this.expanded=value;this.policy.reset();this.retryMode=null;
        this.plan=this.plans[Number(value)];
        this.trace("switch "+old+" to "+profileName(this.plan.source)+" "+(value?"fullscreen":"home"));
        this.full.textContent=value?'Close':'Fullscreen';this.full.hidden=false;
        this.node.classList.toggle('expanded',value);
        this.motorState='inactive';this.motorNotice.textContent='Connecting…';this.updateMotorControls(false);
        this.fitButton.hidden=this.resetButton.hidden=this.nativeButton.hidden=!value;
        this.fill=false;this.fitButton.textContent='Fill';this.resetZoom();this.clearGestures();
        this.node.classList.remove('controls-hidden');
        if(value)this.showControls();
        this.start();
    }
    update(card){
        const changed=cameraCandidates(card).join()!==cameraCandidates(this.card).join(),wasReady=this.card.ready;
        this.card=card;this.title.textContent=card.name;this.updateMotorControls(this.first!==null);
        if(changed||wasReady!==card.ready){this.stop("refresh");this.resetPlan();}
        if(!this.player&&!this.timer)this.start();
    }
    eligible(){return !nativeTesting&&shouldPlay(active,document.hidden,page,focused?.card.id||null,this.card.id);}
    suspend(){this.mute();this.stop('hidden');this.setStatus('Paused');}
    async warmSuspend(){
        const p=this.player,source=this.currentSource;
        this.mute();
        if(p&&this.first!==null&&source){try{await api('homecam/warm',{src:source},{method:'POST'});}catch{}}
        if(!this.eligible()&&this.player===p)this.suspend();
    }
    start(){
        if(!this.eligible()){this.setStatus('Paused');return;}
        if(this.player||this.timer||this.checkingFailure)return;
        if(!this.hintsLoaded){this.loadHints();return;}
        this.retry.hidden=true;
        this.prepare.hidden=!needsRenewal(this.card)&&this.card.sessionState!=='unreachable';
        this.prepare.textContent=this.card.sessionState==='unreachable'?'Refresh credentials':'Restore connection';
        if(!this.card.ready){
            if(this.card.sessionState==='unreachable'){this.setStatus('Camera unreachable',false,'Saved credentials retained');this.retry.hidden=false;}
            else if(this.card.sessionState==='rejected'){this.setStatus('Session rejected',false,'Refresh required');}
            else this.setStatus('Connecting',false,'Waiting for local session');
            return;
        }
        const mode=this.plan.locked?(this.retryMode||this.plan.mode):this.plan.mode;
        const source=this.plan.source;
        if(!mode||!source){this.setStatus('Connection unavailable');this.retry.hidden=false;return;}
        this.setStatus('Connecting…');this.stats.textContent='';
        const p=document.createElement('homecam-video');this.player=p;
        p.mode=mode;p.pcConfig={...p.pcConfig,iceServers:[]};p.background=false;p.visibilityCheck=false;p.visibilityThreshold=0;
        p.onFailure=reason=>{if(this.player===p)this.fail(reason);};
        this.view.insertBefore(p,this.overlay);
        this.started=this.lastFrame=performance.now();this.first=null;this.lastMediaTime=-1;
        this.currentSource=source;this.currentMode=mode;this.lastSample=performance.now();this.lastFrames=0;this.lastDropped=0;this.waitCount=0;
        this.trace("start "+profileName(source)+" "+mode);
        const video=p.video;
        video.addEventListener('error',()=>{if(this.player===p)this.fail("media");});
        for(const type of ["playing","waiting","stalled","resize"]){video.addEventListener(type,()=>{if(this.player===p&&verbosePlayback)this.trace("media "+type);});}
        video.addEventListener('waiting',()=>{if(this.player===p&&this.first!==null&&++this.waitCount>=2&&!p.relaxedBuffer){p.relaxedBuffer=true;this.trace('buffer relaxed');}});
        video.addEventListener('resize',()=>{if(this.player===p)this.applyZoom();});
        this.applyZoom();
        video.addEventListener('playing',()=>{if(this.player===p&&!video.requestVideoFrameCallback)this.frame();});
        if(video.requestVideoFrameCallback){
            const cb=()=>{if(this.player!==p)return;this.frame();this.frameId=video.requestVideoFrameCallback(cb);};
            this.frameId=video.requestVideoFrameCallback(cb);
        }
        this.probeObserved=false;
        this.currentSource=source;
        p.src=endpoint('ws',{src:source});
    }
    frame(){
        const now=performance.now();this.lastFrame=now;
        if(this.first===null){this.first=now;event('Camera first frame '+Math.round(now-this.started)+' ms');const v=this.player.video;this.trace('first '+profileName(this.currentSource)+' '+this.currentMode+' '+metric(v.videoWidth)+'x'+metric(v.videoHeight)+' '+metric(now-this.started)+' ms');this.setStatus('Live',true,'');if(protocolDebug)this.sampleProtocol();if(this.expanded)this.checkMotor();if(this.audioWanted)this.startAudio();}
        if(now-this.first>=15000)this.policy.stable();
    }
    tick(){
        const p=this.player;if(!p)return;const v=p.video;
        if(!v.requestVideoFrameCallback&&v.currentTime!==this.lastMediaTime&&v.readyState>=2){this.lastMediaTime=v.currentTime;this.frame();}
        const quality=v.getVideoPlaybackQuality?.();
        if(this.first!==null){
            if(verbosePlayback&&performance.now()-this.lastSample>=10000)this.sample(p,quality);
            this.stats.textContent=(v.videoWidth?(v.videoWidth>=2304&&v.videoHeight>=1296?'2K · ':v.videoWidth<=640?'SD · ':'')+v.videoWidth+'×'+v.videoHeight:'Video')+' · Local';
            if(!this.plan.locked&&!this.probeObserved&&v.videoWidth>0&&v.videoHeight>0&&performance.now()-this.first>=(this.expanded?2000:0)){
                this.probeObserved=true;
                const profile=this.plan.source.endsWith('_q3')?'3':this.plan.source.endsWith('_qauto')?'auto':this.plan.source.endsWith('_sd')?'sd':'hd';
                event('Quality '+profile+' '+v.videoWidth+'x'+v.videoHeight);
                const action=this.plan.observe(v.videoWidth,v.videoHeight);
                if(action==='stay'&&this.plan.locked)this.saveHint(this.currentSource,this.currentMode,v.videoWidth*v.videoHeight);
                if(action==='next'||action==='best'){this.trace('switch '+profile+' to '+profileName(this.plan.source)+' '+(action==='best'?'best':'probe'));this.switchQuality();return;}
            }
        }
        if(active&&!document.hidden&&performance.now()-this.lastFrame>12000)this.fail('watchdog');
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
        const interval=frameDelta(frames,dropped,this.lastFrames,this.lastDropped,elapsed);
        const fps=quality?metric(interval.fps):0;
        this.lastSample=now;this.lastFrames=frames;this.lastDropped=dropped;
        const v=p.video;
        let buffered=0;
        try{for(let i=0;i<v.buffered.length;i++)if(v.currentTime>=v.buffered.start(i)&&v.currentTime<=v.buffered.end(i))buffered=metric((v.buffered.end(i)-v.currentTime)*1000);}catch{}
        let vc=videoCodec(p.mseCodecs),ac=audioCodec(p.mseCodecs);
        if(p.mode==='mse'&&ac==='unknown')ac='none';
        if(p.pc){
            try{
                const reports=await p.pc.getStats();
                for(const report of reports.values()){
                    if(report.type!=='inbound-rtp'||!report.codecId)continue;
                    const mime=reports.get(report.codecId)?.mimeType||'';
                    if(mime.startsWith('video/'))vc=videoCodec(mime);
                    if(mime.startsWith('audio/'))ac=audioCodec(mime);
                }
                if(!v.srcObject?.getAudioTracks?.().length)ac='none';
            }catch{}
        }
        if(this.player!==p||!verbosePlayback)return;
        this.trace('sample '+profileName(this.currentSource)+' '+this.currentMode+' '+metric(v.videoWidth)+'x'+metric(v.videoHeight)+' video '+vc+' audio '+ac+' fps '+fps+' frames '+interval.frames+' dropped '+interval.dropped+' buffered '+buffered+' ms');
    }
    stop(reason="other"){
        this.motorCheck++;this.motorState='inactive';this.updateMotorControls(false);
        if(this.player)this.trace("stop "+reason);
        this.stopAudio();
        if(this.timer!==null){clearTimeout(this.timer);this.timer=null;}
        const p=this.player;this.player=null;
        if(p){p.disposed=true;if(this.frameId&&p.video.cancelVideoFrameCallback)p.video.cancelVideoFrameCallback(this.frameId);clearTimeout(p.reconnectTID);clearTimeout(p.disconnectTID);p.ondisconnect();p.remove();}
        this.frameId=0;this.first=null;this.audio.textContent=this.audioWanted?'Connecting audio…':'Unmute';
    }
    switchQuality(){
        this.stop("switch");
        if(!this.eligible())return;
        this.setStatus('Optimizing quality…');
        this.timer=setTimeout(()=>{this.timer=null;this.start();},750);
    }
    async fail(reason="unknown"){
        if(!this.player||this.checkingFailure)return;
        this.trace("failure "+reason+" "+profileName(this.currentSource)+" "+this.currentMode);
        this.stop("failure");
        if(!this.eligible())return;
        this.checkingFailure=true;
        let status;
        try{status=await(await api('homecam/prepare',{src:this.card.hd})).json();}catch{}
        this.checkingFailure=false;
        if(sessions.get(this.card.id)!==this||this.player||!this.eligible())return;
        if(status&&['rejected','unreachable','expired','missing'].includes(status.sessionState)){
            const prior=this.card.sessionState;
            this.card={...this.card,ready:false,sessionState:status.sessionState};this.start();
            if(prior!==status.sessionState&&status.sessionState==='unreachable')sessionToast('unreachable');
            if(prior!==status.sessionState&&status.sessionState==='rejected')sessionToast('rejected');
            if(needsRenewal(this.card))automaticRenewal();
            return;
        }
        if(status?.sessionState==='checking'){
            this.setStatus('Checking…',false,'Waiting for local camera response');this.retry.hidden=false;return;
        }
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
    async recheck(){
        this.stop();this.setStatus('Checking…');
        try{
            if(this.card.sessionState==='unreachable'){
                await api('homecam/session-retry',{src:this.card.hd},{method:'POST'});
            }
            const cards=await(await api('homecam/cameras')).json();renderCards(cards);if(!this.player&&!this.timer)this.start();
            if(needsRenewal(this.card))automaticRenewal();
        }catch(e){this.setStatus('Connection unavailable',false,'Try again in a moment');this.retry.hidden=false;}
    }
    mute(){
        this.audioWanted=false;this.stopAudio();this.audio.textContent='Unmute';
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
            video.muted=false;this.player.play();this.audio.textContent='Mute';this.trace('audio embedded-rtc');return;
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
        this.audio.textContent='Connecting audio…';
        const ready=()=>{
            if(this.audioPlayer!==p||!this.audioWanted||!p.video.srcObject?.getAudioTracks?.().length)return;
            if(this.audioTimer!==null){clearTimeout(this.audioTimer);this.audioTimer=null;}
            p.video.muted=false;p.play();this.audio.textContent='Mute';this.trace('audio rtc-track');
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
            this.player.video.muted=false;this.player.play();this.audio.textContent='Mute';this.trace('audio mse-track');
        }else{
            this.audioWanted=false;this.audio.textContent='Audio unavailable · Retry';this.trace('audio unavailable');
        }
    }
    toggleAudio(){
        if(!this.player||this.first===null)return;
        if(this.audioWanted){this.audioWanted=false;this.stopAudio();this.audio.textContent='Unmute';this.trace('audio muted');return;}
        for(const other of sessions.values())if(other!==this){other.audioWanted=false;other.stopAudio();other.audio.textContent='Unmute';}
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
        if(!this.expanded||!active||document.hidden||this.first===null||this.motorState!=='ready'||this.motorBusy||performance.now()-this.motorLast<650)return;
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
        if(!this.expanded||!this.player||this.first===null||nativeTesting)return;
        const source=this.currentSource;nativeTesting=true;
        // Retain the active 2K connection briefly across the explicit native handoff.
        try{await api('homecam/warm',{src:source},{method:'POST'});}catch{}
        for(const s of sessions.values())s.suspend();
        try{const r=await nativeCall('native-video',{source});if(r.status!==200)throw Error('Native test unavailable');}
        catch{window.homecamNativeClosed();}
    }
    fullscreen(){
        if(this.expanded){exitFullscreen();return;}
        if(!this.player||this.first===null)return;
        if(focused)exitFullscreen();
        previousScroll=window.scrollY;focused=this;
        for(const other of sessions.values())if(other!==this)other.warmSuspend();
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
    for(const other of sessions.values())if(other!==session)other.start();
    nativeCall('fullscreen',{enabled:false}).catch(()=>{});
    window.scrollTo(0,previousScroll);
    return true;
}
window.homecamBack=()=>{if(exitFullscreen())return true;if(page==='settings'){showPage('home');return true;}return false;};
window.homecamNativeClosed=()=>{nativeTesting=false;for(const s of sessions.values())if(s.eligible())s.start();};
window.addEventListener('resize',()=>{if(focused)focused.applyZoom();});
function renderCards(cards){
    if(!Array.isArray(cards))throw new Error('Invalid camera registry');
    const safe=cards.filter(isCard), ids=new Set(safe.map(c=>c.id));
    for(const [id,session] of sessions)if(!ids.has(id)){session.dispose();sessions.delete(id);}
    for(const card of safe){
        let session=sessions.get(card.id);
        if(!session){session=new CameraSession(card);sessions.set(card.id,session);$('cameras').append(session.node);session.start();}
        else session.update(card);
    }
    $('empty').hidden=safe.length>0;
    $('emptyMessage').textContent='No cameras found yet. Sign in to sync your Xiaomi cameras.';
    $('add').hidden=false;$('reload').hidden=true;
    $('connection').textContent=safe.length+' '+(safe.length===1?'camera':'cameras')+' · Local';
    const select=$('rdtCamera'),prior=select.value;
    select.replaceChildren(...safe.filter(c=>c.model==='chuangmi.camera.029b06').map(c=>new Option(c.name,c.hd)));
    if([...select.options].some(o=>o.value===prior))select.value=prior;
    $('rdtTest').disabled=rdtBusy||!select.options.length;
    $('devices').replaceChildren(...(safe.length?safe.map(card=>{
        const row=el('div','deviceRow'),info=el('div');info.append(el('strong',null,card.name),el('p','muted',card.model||'Xiaomi camera'));
        row.append(info,el('span','deviceStatus'+(card.ready?' ready':''),card.ready?'Prepared':card.sessionState==='unreachable'?'Local retry':'Needs renewal'));return row;
    }):[el('p','muted','No cameras registered yet.')]));

}
let refreshing=false;
async function refreshCards(){
    if(refreshing)return;refreshing=true;
    try{renderCards(await(await api('homecam/cameras')).json());window.homecamReady=true;if(sessions.size)automaticRenewal();else if(!onboardingAttempted)resumeOnboarding();return true;}
    catch(e){$('connection').textContent='Unavailable';$('empty').hidden=false;$('emptyMessage').textContent=e.message;$('reload').hidden=false;return false;}
    finally{refreshing=false;}
}

function showPage(next){
    if(rdtBusy&&next==='home')return;
    if(focused&&next!=='home')exitFullscreen();
    if(next!=='home'&&next!=='settings')return;
    page=next;$('home').hidden=next!=='home';$('setup').hidden=next!=='settings';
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
$('settings').onclick=openSetup;
$('backHome').onclick=()=>showPage('home');
$('add').onclick=openSetup;
$('reload').onclick=refreshCards;
$('diagnostics').onclick=()=>nativeCall('diagnostics').catch(()=>{});
$('rdtExport').onclick=async()=>{
    if(rdtBusy||page!=='settings'||!active||document.hidden)return;
    try{await nativeCall('rdt-export');}catch{$('rdtStatus').textContent='Sample export unavailable.';}
};
$('rdtTest').onclick=async()=>{
    if(rdtBusy||cloudBusy||page!=='settings'||!active||document.hidden)return;
    const src=$('rdtCamera').value;
    if(![...sessions.values()].some(s=>s.card.hd===src&&s.card.model==='chuangmi.camera.029b06'))return;
    rdtBusy=true;cloudBusy=true;$('rdtTest').disabled=true;$('rdtCamera').disabled=true;$('rdtExport').disabled=true;
    $('rdtStatus').textContent='Testing local SD access. Keep this screen open; no video processing.';
    try{
        const r=await controlFetch('homecam/rdt-test',{src},{method:'POST'});
        if(!r.ok){
            $('rdtStatus').textContent=r.status===409?'Camera not ready or test busy. View the camera live first.':r.status===429?'Test cooldown: wait one minute.':'Test unavailable (status '+r.status+').';
            return;
        }
        const a=await r.json();
        const stages={'auth-failed':'Local authentication failed','index-failed':'Recording index not retrieved','no-completed-clip':'Index read, no completed clip found','file-failed':'Index read, file not verified','save-failed':'File received, cache save failed','candidate-saved':'MP4 candidate saved in app cache'};
        const stage=stages[a.stage]||'Unknown result';
        const count=metric(a.clips),bytes=metric(a.bytes),index=metric(a.indexMs),file=metric(a.fileMs);
        const mode=a.mode==='declared-length'?'declared length':a.mode==='idle-unverified'?'idle terminated; completeness not proven':'';
        const reason=['cancelled','timeout','closed','truncated','limit','framing','tcp-frame','cs2-frame','cs2-data','short-command','short-encrypted','short-index','short-file','index-excess','file-excess','index-format','mp4-format','mp4-header','mp4-prefix','mp4-envelope','mp4-size','mp4-truncated','mp4-ftyp','mp4-boxes','key-material','transport','auth-write','auth-read','auth-unknown','auth-rejected','storage','other'].includes(a.reason)?' · '+a.reason:'';
        $('rdtStatus').textContent=stage+' · '+count+' clips · index '+index+' ms · '+bytes+' bytes · file '+file+' ms'+(mode?' · '+mode:'')+reason+(typeof a.sha256==='string'&&/^[a-f0-9]{64}$/.test(a.sha256)?' · SHA-256 '+a.sha256:'');
    }catch{$('rdtStatus').textContent='Local test interrupted or timed out. No automatic retry.';}
    finally{rdtBusy=false;cloudBusy=false;$('rdtCamera').disabled=false;$('rdtExport').disabled=false;$('rdtTest').disabled=!$('rdtCamera').options.length;}
};
$('updates').onclick=()=>nativeCall('updates').catch(()=>{});
$('protocolDebug').onchange=()=>getProtocolDebug($('protocolDebug').checked);
$('verbose').onchange=()=>{verbosePlayback=$('verbose').checked;nativeCall('verbose',{enabled:verbosePlayback}).catch(()=>{});};
$('region').onchange=()=>getPrefs(true).catch(()=>{});
$('auto').onchange=()=>getPrefs(true).catch(()=>{});
$('reauth').onclick=()=>{$('login').hidden=false;$('login').elements.username.focus();};

// A successful cloud operation starts a mandatory 20-second guard cooldown.
// Wait once, do not poll or retry after a server/guard error. Stop when backgrounded.
async function normalWait(){
    for(let i=21;i>0;i--){
        if(!active||document.hidden)throw new Error('Continue when the app is open.');
        setupStatus('Connecting cameras automatically… '+i+'s');
        await sleep(1000);
    }
    if(!active||document.hidden)throw new Error('Continue when the app is open.');
}
// Read the authoritative backend guard. No failed cloud request is retried.
async function waitForRenewal(session,manual=false){
    const status=await(await api('homecam/prepare',{src:session.card.hd})).json();
    if(status.ready||(!manual&&status.sessionState==='unreachable'))return false;
    const seconds=Math.ceil(Number(status.retryAfter));
    if(status.busy)throw Error('Another cloud request or verification is in progress.');
    if(status.security||!Number.isFinite(seconds)||seconds>21){sessionToast('paused');throw Error('Cloud renewal paused for account protection.');}
    for(let i=seconds;i>0;i--){
        if(!active||document.hidden)throw Error('Continue when the app is open.');
        session.setStatus('Refreshing in '+i+'s',false,'Waiting for safe cloud cooldown · '+i+'s');
        await sleep(1000);
    }
    if(!active||document.hidden)throw Error('Continue when the app is open.');
    return true;
}
async function prepareOne(session,manual=false,automatic=false){
    session.prepare.disabled=true;
    try{
        if(!await waitForRenewal(session,manual)){
            renderCards(await(await api('homecam/cameras')).json());return;
        }
        if(automatic){await getPrefs();if(!prefs.auto||!prefs.wifi)throw Error('Renewal requires your consent and validated Wi-Fi.');}
        if(!active||document.hidden)throw Error('Continue when the app is open.');
        session.stop();session.setStatus('Refreshing…',false,'Restoring local session');sessionToast('renewing');
        const renewalMode=manual?'manual':automatic?'automatic':'setup';
        event('Session renewal C'+session.number+' '+renewalMode+' requested');
        const r=await controlFetch('homecam/prepare',{src:session.card.hd},{method:'POST'});
        event('Session renewal C'+session.number+' '+renewalMode+' '+(r.ok?'success':'failed'));
        event('API POST homecam/prepare '+r.status);
        if(!r.ok){if(r.status===423||r.status===429)sessionToast('paused');throw Error(cloudError(r)||'Session renewal unavailable');}
        sessionToast('renewed');
        renderCards(await(await api('homecam/cameras')).json());
    }catch(e){session.setStatus('Connection unavailable',false,e.message);session.prepare.hidden=!needsRenewal(session.card)&&session.card.sessionState!=='unreachable';throw e;}
    finally{session.prepare.disabled=false;}
}
async function renewAll(waitFirst=false,automatic=false){
    // Guard status replaces fixed per-camera wait, including after discovery.
    const completed=new Set();
    for(let n=0;n<8;n++){
        if(!active||document.hidden)break;
        const pending=[...sessions.values()].filter(s=>needsRenewal(s.card)&&!completed.has(s.card.id)&&(!automatic||!renewalAttempts.has(s.card.id)));
        if(!pending.length)break;
        const session=pending.find(s=>s.card.id===priorityCamera)||pending[0];priorityCamera=null;
        if(automatic){await getPrefs();if(!prefs.auto||!prefs.wifi)break;}
        completed.add(session.card.id);renewalAttempts.add(session.card.id);
        await prepareOne(session,false,automatic);
    }
}
async function automaticRenewal(){
    if(cloudBusy||!active||document.hidden||![...sessions.values()].some(s=>needsRenewal(s.card)&&!renewalAttempts.has(s.card.id)))return;
    try{await getPrefs();}catch{return;}
    if(cloudBusy||!active||document.hidden)return;
    if(!prefs.auto||!prefs.wifi){for(const s of sessions.values())if(needsRenewal(s.card))s.setStatus('Unavailable',false,'Restore connection when online');return;}
    cloudBusy=true;
    try{await renewAll(false,true);setupStatus('');}
    catch(e){setupStatus(e.message);}
    finally{cloudBusy=false;}
}
async function prepareCamera(session){
    if(!needsRenewal(session.card)&&session.card.sessionState!=='unreachable')return;
    if(cloudBusy){
        if(needsRenewal(session.card)){priorityCamera=session.card.id;session.setStatus('Queued',false,'Next available renewal');}
        else session.setStatus('Camera unreachable',false,'Wait for current renewal, then retry locally or refresh');
        return;
    }
    cloudBusy=true;
    try{renewalAttempts.add(session.card.id);await prepareOne(session,true);}
    catch(e){setupStatus(e.message);}
    finally{cloudBusy=false;}
}
async function syncAll(waitFirst=false){
    if(waitFirst)await normalWait();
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
    await renewAll(true);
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
            $('challenge').querySelector('button').disabled=true;
            try{await normalWait();}finally{$('challenge').querySelector('button').disabled=false;}
            setupStatus('Verification required');return;
        }
        if(!r.ok)throw new Error(cloudError(r)||'Sign-in failed. Do not repeatedly retry.');
        $('challenge').hidden=true;$('login').reset();await refreshAccounts();firstLogin=false;
        await syncAll(true);
    }catch(e){setupStatus(e.message);if(!sessions.size)showPage('settings');}
    finally{cloudBusy=false;}
}
$('login').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams(new FormData(e.target));e.target.elements.password.value='';auth(data);};
$('challenge').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams([[challengeType,$('code').value]]);$('code').value='';auth(data);};
setInterval(()=>{for(const session of sessions.values())session.tick();},1000);
function setActive(value){
    const next=!!value&&!document.hidden;
    if(active===next)return;active=next;
    for(const session of sessions.values()){
        session.mute();session.stop('pause');session.policy.reset();
        if(active)session.start();else session.setStatus('Paused');
    }
    if(!active)controlFetch('homecam/warm',{release:'all'},{method:'POST'}).catch(()=>{});
    if(active&&window.homecamReady)refreshCards();
}
let hostActive=true;
window.homecamSetActive=value=>{hostActive=!!value;setActive(hostActive);};
document.addEventListener('visibilitychange',()=>setActive(hostActive));
window.addEventListener('pagehide',()=>{for(const session of sessions.values())session.stop();});
let bootAttempts=0, nextBoot=0, bootBusy=false;
window.homecamStart=async()=>{
    if(window.homecamReady||refreshing||bootBusy||bootAttempts>=3||performance.now()<nextBoot)return;
    bootAttempts++;bootBusy=true;
    getPrefs().catch(()=>{});getProtocolDebug();
    try{const r=await nativeCall('media-ticket');if(r.status!==200||!/^[0-9a-f]{64}$/.test(r.body))throw Error('Media authorization unavailable');mediaTicket=r.body;}
    catch{nextBoot=performance.now()+500*bootAttempts;bootBusy=false;return;}
    try{if(!await refreshCards())nextBoot=performance.now()+500*bootAttempts;}finally{bootBusy=false;}
};
