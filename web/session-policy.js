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
