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

// Experimental handoff admission only. The player/engine must enforce this
// deadline and independently confirm that the released producer has stopped.
// No overlap is enabled by importing this policy.
export const overlapBudgetMs=3000;
export const overlapCooldownMs=30000;
export class OverlapGate {
    constructor(){this.sequence=0;this.pending=null;this.disabled=false;this.nextAt=0;}
    begin({enabled,foreground,card,source,target,mode,ageMs,width,height,now}){
        if(enabled!==true||foreground!==true||this.disabled||this.pending||
            !Number.isFinite(now)||now<this.nextAt||!isCard(card)||!card.ready||
            card.sessionState==='checking'||mode!=='mse'||
            !Number.isFinite(ageMs)||ageMs<0||ageMs>1500||
            width!==640||height!==360||source!=='hc_'+card.id+'_sd'||
            source!==card.sd||target!=='hc_'+card.id+'_q3'||
            !Array.isArray(card.candidates)||!card.candidates.includes(target))return null;
        const token=++this.sequence;
        this.pending={token,deadline:now+overlapBudgetMs,lastAt:now,outcome:null};
        return {token,deadline:this.pending.deadline};
    }
    // Once a terminal decision is made, neither this token nor any new one can
    // admit another candidate until cleanup is confirmed. At the exact deadline
    // timeout wins even if a frame callback arrives in the same event-loop turn.
    decide(token,{now,foreground,rendered=false,width=0,height=0,failed=false}){
        const p=this.pending;
        if(!p||p.token!==token||p.outcome!==null)return 'stale';
        let outcome='wait';
        if(!Number.isFinite(now)||now<p.lastAt||foreground!==true)outcome='cancel';
        else if(now>=p.deadline)outcome='timeout';
        else if(failed)outcome='error';
        else if(rendered)outcome=width===2304&&height===1296?'commit':'resolution';
        if(Number.isFinite(now)&&now>=p.lastAt)p.lastAt=now;
        if(outcome!=='wait')p.outcome=outcome;
        return outcome;
    }
    // A failed/unknown cleanup disables overlap for the entire controller
    // lifetime. Confirmation must concern camera producer release, not DOM removal.
    released(token,now,confirmed){
        const p=this.pending;
        if(!p||p.token!==token||p.outcome===null)return false;
        const safe=confirmed===true&&Number.isFinite(now)&&now>=p.lastAt;
        this.pending=null;
        if(!safe||p.outcome!=='commit')this.disabled=true;
        else this.nextAt=now+overlapCooldownMs;
        return safe;
    }
}
