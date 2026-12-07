// Deterministic per-camera policy. No cloud actions are performed by this class.
export class PlaybackPolicy {
    constructor(modes, maxRetries=5) {
        this.modes=[...new Set(modes)];
        this.maxRetries=maxRetries;
        this.reset();
    }
    reset(){this.failures=0;this.index=0;}
    get mode(){return this.modes[this.index]||null;}
    fail(random=Math.random()){
        this.failures++;
        if(!this.mode || this.failures>this.maxRetries)return null;
        this.index=(this.index+1)%this.modes.length;
        return Math.min(1000*2**(this.failures-1),16000)+Math.floor(Math.max(0,Math.min(1,random))*500);
    }
    stable(){this.failures=0;}
}
export function playableModes(env=globalThis){
    const modes=[];
    if(env.MediaSource||env.ManagedMediaSource)modes.push('mse');
    if(env.RTCPeerConnection)modes.push('webrtc');
    return modes;
}
export function isCard(card){
    if(!card||typeof card.id!=='string'||!(/^[0-9a-f]{32}$/.test(card.id))||typeof card.name!=='string'||typeof card.ready!=='boolean')return false;
    const legacy=card.hd==='homecam_hd';
    return (legacy||card.hd==='hc_'+card.id+'_hd')&&(!card.sd||card.sd===(legacy?'homecam_sd':'hc_'+card.id+'_sd'));
}

// Bounded sequential quality probe; choose by decoded pixel count, not label.
// A successful 2304x1296 frame ends the search immediately. No resolution is fabricated.
export function cameraCandidates(card){
    const allowed=new Set([card.hd,card.sd,'hc_'+card.id+'_q3','hc_'+card.id+'_qauto'].filter(Boolean));
    const supplied=Array.isArray(card.candidates)?card.candidates.filter(x=>allowed.has(x)):[];
    return [...new Set([...supplied,card.hd,card.sd].filter(Boolean))].slice(0,4);
}
export class ResolutionPlan {
    constructor(candidates,modes,targetPixels=2304*1296){
        this.candidates=[...new Set(candidates)].slice(0,4);
        this.modes=[...new Set(modes)];this.targetPixels=targetPixels;
        this.index=0;this.modeIndex=0;this.best=null;this.locked=false;
    }
    get source(){return this.locked?this.best?.source:this.candidates[this.index];}
    get mode(){return this.locked?this.best?.mode:this.modes[this.modeIndex];}
    advance(){
        this.index++;this.modeIndex=0;
        if(this.index<this.candidates.length)return 'next';
        this.locked=true;
        return this.best?'best':'failed';
    }
    // If the selected profile later becomes unusable, remove it for this session
    // and probe remaining profiles. The rejected candidate is not reintroduced
    // until an explicit retry or a new registry generation.
    rejectSelected(){
        const failed=this.source;
        this.candidates=this.candidates.filter(x=>x!==failed);
        this.index=0;this.modeIndex=0;this.best=null;
        this.locked=this.candidates.length===0;
        return this.locked?'failed':'next';
    }
    failure(){
        if(this.locked)return 'retry';
        this.modeIndex++;
        if(this.modeIndex<this.modes.length)return 'next';
        return this.advance();
    }
    observe(width,height){
        if(this.locked||!Number.isInteger(width)||!Number.isInteger(height)||width<1||height<1)return 'stay';
        const pixels=width*height;
        if(!this.best||pixels>this.best.pixels)this.best={source:this.source,mode:this.mode,pixels};
        if(pixels>=this.targetPixels){this.locked=true;return 'stay';}
        const current=this.source,mode=this.mode,result=this.advance();
        if(result==='best'&&this.best.source===current&&this.best.mode===mode)return 'stay';
        return result;
    }
}

// Home accepts the first working SD stream (or its first working fallback).
// Fullscreen independently searches for the maximum decoded resolution.
export function viewingPlan(card,modes,fullscreen=false,hint=null){
    const candidates=cameraCandidates(card);
    const ordered=fullscreen?candidates:[...new Set([card.sd,...candidates].filter(Boolean))];
    const preferred=hint&&modes.includes(hint.mode)&&ordered.includes(hint.source)&&
        (fullscreen?hint.pixels>=2304*1296:hint.source===card.sd&&hint.pixels<=640*360);
    const sources=preferred?[hint.source,...ordered.filter(s=>s!==hint.source)]:ordered;
    const transports=preferred?[hint.mode,...modes.filter(m=>m!==hint.mode)]:modes;
    return new ResolutionPlan(sources,transports,fullscreen?2304*1296:1);
}

// Transform in viewport-centred coordinates, preserving aspect ratio.
// Fit shows the entire image. Fill crops to the viewport, never stretches.
export function zoomBounds(viewWidth,viewHeight,videoWidth,videoHeight,zoom,fill=false){
    if(![viewWidth,viewHeight,videoWidth,videoHeight].every(n=>Number.isFinite(n)&&n>0))return {x:0,y:0};
    const ratio=fill?Math.max(viewWidth/videoWidth,viewHeight/videoHeight):Math.min(viewWidth/videoWidth,viewHeight/videoHeight);
    return {x:Math.max(0,(videoWidth*ratio*zoom-viewWidth)/2),y:Math.max(0,(videoHeight*ratio*zoom-viewHeight)/2)};
}
export function clampZoom(value){return Math.min(5,Math.max(1,Number.isFinite(value)?value:1));}
export function clampPan(value,limit){return Math.min(limit,Math.max(-limit,Number.isFinite(value)?value:0));}

// Use a conservative live-edge target, reverting toward upstream's ~1s
// equilibrium on stalls. Never seek across a gap or force a new connection.
export function livePlaybackRate(gap, relaxed=false){
    if(!Number.isFinite(gap)||gap<0)return 1;
    const target=relaxed?1:0.65;
    if(gap>1.5)return Math.min(2,gap);
    return Math.max(0.5,Math.min(1.3,1+(gap-target)*1.5));
}
export function shouldPlay(active,hidden,page,focused,id){
    return active&&!hidden&&page==='home'&&(!focused||focused===id);
}
export function frameDelta(total,dropped,previousTotal,previousDropped,ms){
    const frames=Math.max(0,total-previousTotal);
    const lost=Math.min(frames,Math.max(0,dropped-previousDropped));
    return {frames,dropped:lost,fps:Math.round((frames-lost)*1000/Math.max(1,ms))};
}

// Credential requests are not playback retries. Never use cloud for a transport or decoder failure.
export function needsRenewal(card){
    return !card.ready&&['missing','expired','rejected','auth-unknown'].includes(card.sessionState||'missing');
}
// Explicit recovery requires a known credential-related state, not a
// missing/unknown status, a transport error, or an already usable session.
export function canRestoreConnection(card){
    return isCard(card)&&!card.ready&&['missing','expired','rejected','auth-unknown'].includes(card.sessionState);
}
// Explicit Sync is a fresh user-authorized pass, not a continuation of a
// previously exhausted automatic pass. The engine cloud guard still applies.
export function renewalPass(automatic,attempted){return automatic?attempted:new Set();}
export function nextRenewal(cards,attempted){
    return cards.find(card=>needsRenewal(card)&&!attempted.has(card.id));
}

// A new playback intent (pause, profile change, disposal) invalidates pending work.
export class PlaybackEpoch {
    constructor(){this.value=0;}
    invalidate(){this.value++;}
    token(){return this.value;}
    current(token){return token===this.value;}
}
export function bootstrapHints(snapshot,id){
    if(!/^[0-9a-f]{32}$/.test(id)||!snapshot||typeof snapshot!=='object')return [null,null];
    return ['home','full'].map(slot=>snapshot[id+':'+slot]||null);
}

// Retain a healthy decoder only for the exact requested alias and transport.
// Never substitute a lower quality source for the requested fullscreen profile.
export function reusablePlayback(plan,source,mode,hasFrame,ageMs){
    return !!plan?.source&&plan.source===source&&plan.mode===mode&&hasFrame===true&&Number.isFinite(ageMs)&&ageMs>=0&&ageMs<=1500;
}
// A decoded target-size frame needs no extra observation delay. Lower quality
// still gets a short stabilization interval before advancing the quality plan.
export function shouldObserveQuality(plan,width,height,elapsedMs,fullscreen){
    if(!plan||plan.locked||!Number.isInteger(width)||!Number.isInteger(height)||width<=0||height<=0)return false;
    return width*height>=plan.targetPixels||!fullscreen||elapsedMs>=2000;
}
export const warmHandoffBudgetMs=250;

 // Explicit benchmark uses one known SD and one registered high profile, no fallback dial.
export function benchmarkProfiles(card){
    const high=cameraCandidates(card).find(s=>s.endsWith('_q3'))||card.hd;
    return card.ready&&card.sessionState!=='checking'&&card.sd&&high&&card.sd!==high?[card.sd,high]:[];
}
export function benchmarkOutcome(profile,width,height,frames,stalled,failed){
    if(failed||stalled||frames<1)return 'failed';
    if(profile==='sd'&&width>0&&height>0&&width<=640&&height<=360)return 'pass';
    if(profile==='high'&&width>=2304&&height>=1296)return 'pass';
    return 'resolution';
}

 // Startup includes transport/authentication and engine media probing, unlike
 // a stall after a decoded frame. These are local UI budgets, not camera specs.
export const startupWatchdogMs=30000, stallWatchdogMs=12000, settleBudgetMs=25000;
export function watchdogFailure(first,last,now){
    if(!Number.isFinite(last)||!Number.isFinite(now)||now<last)return null;
    return now-last>=(first===null?startupWatchdogMs:stallWatchdogMs)
        ?(first===null?'startup-timeout':'stall-timeout'):null;
}
export class LocalRecovery {
    constructor(){this.reset();}
    reset(){this.attempts=0;}
    next(){return [5000,15000,30000][this.attempts++]??null;}
}

// Same anonymous ordinal as the Go engine, never infer from dashboard order.
export function diagnosticSlot(card){
    const n=card?.diagnosticSlot;
    return Number.isInteger(n)&&n>=1&&n<=9999?n:0;
}

// Only standard numeric MediaError codes; no browser message or URL escapes.
export function mediaErrorCategory(code){
    switch(code){case 1:return 'aborted';case 2:return 'network';case 3:return 'decode';case 4:return 'unsupported';default:return 'unknown';}
}

// Admission recheck after asynchronous native handoff preparation.
export function nativeHandoffAllowed(active,hidden,page,focused,samePlayer,requested){
    return active===true&&hidden===false&&page==='home'&&focused===true&&samePlayer===true&&requested===true;
}

// Late updateend after MediaSource detachment must not touch a removed SourceBuffer.
export function mseBufferAttached(disposed,ms,sb){
    return !disposed&&ms?.readyState==='open'&&Array.from(ms.sourceBuffers||[]).includes(sb);
}

// Only fixed native benchmark outcomes cross the local bridge.
export function nativeBenchmarkResult(status,body){
    return status===200&&['pass','failed','resolution','error','timeout','cancelled'].includes(body)?body:'unavailable';
}

// Longer samples only for the matched standalone 2K comparison.
export function benchmarkSampleMs(sustained,phase){return sustained===true&&['high','native'].includes(phase)?20000:4000;}
export function energyDelta(before,after){
    const thermal=v=>Number.isInteger(v)&&v>=0&&v<=6?v:-1;
    const a=before?.hostCpuMs,b=after?.hostCpuMs;
    const cpu=Number.isSafeInteger(a)&&Number.isSafeInteger(b)&&a>=0&&b>=a&&b-a<=99999999?b-a:-1;
    return {cpu,before:thermal(before?.thermal),after:thermal(after?.thermal)};
}

// Require actual frame callbacks and fresh expected dimensions for a handoff.
export function handoffFrameReady(profile,width,height,age,failed,frameCallbacks){
    if(failed||frameCallbacks!==true||!Number.isFinite(age)||age<0||age>1000)return false;
    return profile==='sd'?width===640&&height===360:profile==='high'&&width===2304&&height===1296;
}
export function benchmarkCancelReason(reason){return ['user','navigation','hidden','background','native','deadline'].includes(reason)?reason:'unknown';}

// Runtime overlap is explicitly enabled per WebView instance. Only the exact
// registered SD/q3 MSE pair is eligible, never generic HD or automatic profiles.
export function runtimeHandoffPair(card,from,to,fromMode,toMode,width,height,age,callbacks){
    if(!isCard(card)||!card.ready||fromMode!=='mse'||toMode!=='mse')return false;
    const sd='hc_'+card.id+'_sd',high='hc_'+card.id+'_q3';
    if(card.sd!==sd||!cameraCandidates(card).includes(high))return false;
    if(from===sd&&to===high)return handoffFrameReady('sd',width,height,age,false,callbacks);
    if(from===high&&to===sd)return handoffFrameReady('high',width,height,age,false,callbacks);
    return false;
}
// One global extra player, but successful/recoverable transitions only cool
// down their own camera and direction. Unknown cleanup disables all overlap.
export class RuntimeHandoffGate {
    constructor(){this.lease=null;this.disabled=false;this.nextAt=new Map();}
    reason(now,key){
        if(this.disabled)return 'disabled';
        if(this.lease)return 'busy';
        if(!Number.isFinite(now)||typeof key!=='string'||!key)return 'ineligible';
        return now<(this.nextAt.get(key)||0)?'cooldown':null;
    }
    acquire(now,key){
        if(this.reason(now,key))return null;
        return this.lease={key};
    }
    owns(lease){return lease!==null&&this.lease===lease;}
    finish(lease,now,success,clean){
        if(!this.owns(lease))return false;
        this.lease=null;
        if(clean!==true||!Number.isFinite(now))this.disabled=true;
        else this.nextAt.set(lease.key,now+(success===true?10000:30000));
        return true;
    }
}
export const selectedRetentionMs=5000,peerRetentionMs=10000;
export function retentionAllowed(count,enabled,ready,source,sd,mode,width,height,age,callbacks){
    return count>=1&&count<=2&&enabled===true&&ready===true&&!!sd&&source===sd&&mode==='mse'&&
        handoffFrameReady('sd',width,height,age,false,callbacks);
}
export function retentionRemaining(deadline,now){
    return Number.isFinite(deadline)&&Number.isFinite(now)?Math.max(0,Math.min(peerRetentionMs,deadline-now)):0;
}

export class MsePendingQueue {
    constructor(){this.parts=[];this.bytes=0;this.peak=0;}
    push(data){
        if(!(data instanceof ArrayBuffer)||data.byteLength===0||data.byteLength>2097152-this.bytes||this.parts.length>=256)return false;
        this.parts.push(data);this.bytes+=data.byteLength;this.peak=Math.max(this.peak,this.bytes);return true;
    }
    take(){
        if(!this.parts.length)return null;
        if(this.parts.length===1){const data=this.parts[0];this.clear();return data;}
        const joined=new Uint8Array(this.bytes);let offset=0;
        for(const data of this.parts){joined.set(new Uint8Array(data),offset);offset+=data.byteLength;}
        this.clear();return joined;
    }
    clear(){this.parts=[];this.bytes=0;}
}
export function mseTrimPoint(start,end){
    if(![start,end].every(Number.isFinite)||start<0||end<=start)return null;
    const cut=end-5;
    return cut-start>=0.5?cut:null;
}
export function stableLiveRate(gap,relaxed,current){
    const target=relaxed?1:0.65;
    if(Number.isFinite(gap)&&Math.abs(gap-target)<=0.08)return 1;
    const rounded=Math.max(0.5,Math.min(2,Math.round(livePlaybackRate(gap,relaxed)*20)/20));
    return Number.isFinite(current)&&Math.abs(current-rounded)<0.049?current:rounded;
}
// Buffered media ahead of the playhead, not end-to-end live latency.
export function bufferedAheadMs(ranges,time){
    if(!ranges||!Number.isFinite(time))return -1;
    try{for(let i=0;i<ranges.length;i++)if(time>=ranges.start(i)&&time<=ranges.end(i))return Math.min(99999999,Math.max(0,Math.round((ranges.end(i)-time)*1000)));}catch{}
    return -1;
}


// Observe only the initial dashboard cohort, at most two diagnostic messages.
export class StartupFrames {
    constructor(){this.pending=new Set();this.total=0;this.ready=0;this.active=false;this.begun=false;}
    begin(sessions){
        if(this.begun)return;
        this.begun=true;
        this.pending=new Set(sessions);
        this.total=this.pending.size;
        this.active=this.total>0&&this.total<=16;
        if(!this.active)this.pending.clear();
    }
    observe(session){
        if(!this.active||!this.pending.delete(session))return null;
        this.ready++;
        if(this.ready===this.total)this.active=false;
        return this.ready===1||this.ready===this.total?{ready:this.ready,total:this.total}:null;
    }
    cancel(){this.active=false;this.pending.clear();this.begun=true;}
}
