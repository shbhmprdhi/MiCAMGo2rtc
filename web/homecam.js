import {VideoRTC} from './video-rtc.js';
const $=id=>document.getElementById(id);
// Native message channel, restricted to this origin and main frame.
let sequence=0;
const pending=new Map();
const channel=window.HomeCamNative;
if(channel)channel.onmessage=e=>{
    let msg;try{msg=JSON.parse(e.data);}catch{return;}
    const entry=pending.get(msg.id);if(!entry)return;
    pending.delete(msg.id);clearTimeout(entry.timer);entry.resolve(msg);
};
function nativeCall(kind,fields={}){
    if(!channel)return Promise.reject(new Error('Secure control unavailable; update Android System WebView.'));
    const id=String(++sequence);
    return new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>{pending.delete(id);reject(new Error('Local control timeout'));},95000);
        pending.set(id,{resolve,reject,timer});
        try{channel.postMessage(JSON.stringify({id,kind,...fields}));}
        catch{clearTimeout(timer);pending.delete(id);reject(new Error('Local control unavailable'));}
    });
}
async function controlFetch(name,params={},options={}){
    const query=new URLSearchParams(params).toString();
    const msg=await nativeCall('request',{method:options.method||'GET',target:'api/'+name+(query?'?'+query:''),body:options.body?.toString()||''});
    const headers=new Headers();
    if(msg.retryAfter)headers.set('Retry-After',msg.retryAfter);
    return new Response([204,205,304].includes(msg.status)?null:msg.body,{status:msg.status,headers});
}
const event=t=>{nativeCall('event',{event:t}).catch(()=>{});};
$('diagnostics').onclick=()=>{nativeCall('diagnostics').catch(()=>{});};
let verbose=false, sampling=false, cloudBusy=false;
$('verbose').onchange=()=>{
    verbose=$('verbose').checked;
    nativeCall('verbose',{enabled:verbose}).catch(()=>{});
    if(verbose) sampleUpstream();
};
function peerClass(address) {
    // No address or source URI is ever emitted to the diagnostic log.
    const ip=String(address||'').match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d+)?$/);
    if(!ip)return 'unknown';
    const [a,b,c,d]=ip.slice(1).map(Number);
    if([a,b,c,d].some(n=>n>255))return 'unknown';
    if(a===127)return 'loopback';
    if(a===10||a===172&&b>=16&&b<=31||a===192&&b===168)return 'private';
    if(a===169&&b===254)return 'link-local';
    return 'public';
}
async function sampleUpstream(){
    if(!verbose||sampling||!configured.has($('quality').value))return;
    sampling=true;
    try{
        const r=await controlFetch('streams',{src:$('quality').value});
        if(!r.ok)throw new Error('sample failed');
        const stream=await r.json();
        if(!verbose)return;
        const active=(stream?.producers||[]).filter(p=>p.remote_addr&&p.format_name?.startsWith('xiaomi'));
        if(!active.length)event('Upstream not connected');
        for(const p of active){
            const protocol=['cs2+tcp','cs2+udp','tutk+udp'].includes(p.protocol)?p.protocol:'other';
            const bytes=Number(p.bytes_recv||0);
            if(Number.isSafeInteger(bytes)&&bytes>=0)event('Upstream '+protocol+' '+peerClass(p.remote_addr)+' bytes '+bytes);
        }
    }catch{if(verbose)event('Upstream sample unavailable');}
    finally{sampling=false;}
}
setInterval(sampleUpstream,5000);
const status=t=>$('status').textContent=t;
const setupStatus=t=>$('setupStatus').textContent=t;
let prepared=false, player=null, first=null, started=0, lastFrame=0, frameId=0, lastMediaTime=-1, retryAt=0, modeUsed='', configured=new Set(), busy=false, challengeType='verify';
const endpoint=(name,params={})=>new URL('api/'+name+'?'+new URLSearchParams(params),location.href);
function cloudError(r){
    const seconds=Number(r.headers.get('Retry-After')||0);
    const minutes=Math.max(1,Math.ceil(seconds/60));
    if(r.status===423)return 'Xiaomi requests paused for account protection. Check your account in Mi Home. Try again after '+minutes+' min.';
    if(r.status===429)return 'Cloud cooldown active. Try again after '+minutes+' min.';
    if(r.status===409)return 'Another Xiaomi request is in progress or verification is required.';
    return '';
}
async function api(name,params={},options={}) {
    const r=await controlFetch(name,params,options);
    event('API '+(options.method||'GET')+' '+name+' '+r.status);
    if(!r.ok) {
        const blocked=cloudError(r);if(blocked)throw new Error(blocked);
        const body=(await r.text()).trim();
        // Only show recognized diagnostics; never echo source URLs or credentials.
        let detail='';
        if(/yaml:|mapping values|did not find expected|cannot unmarshal/i.test(body)) detail=' — configuration format error';
        else if(body.includes('source not supported')) detail=' — camera source not supported';
        else if(body.includes('source from insecure producer')) detail=' — source rejected by security policy';
        else if(body.includes('source with spaces')) detail=' — invalid camera address';
        else if(body.includes('config file disabled')) detail=' — private configuration unavailable';
        else if(name==='homecam/prepare') detail=' — check internet and camera address; credentials not refreshed';
        else if(/permission denied|read-only file system/i.test(body)) detail=' — cannot save private configuration';
        else if(/stream not found/i.test(body)) detail=' — stream not found';
        throw new Error(name+' request failed ('+r.status+')'+detail);
    }
    return r;
}
function showAccountState(count) {
    $('login').hidden=count>0;
    $('signedIn').hidden=count===0;
    $('discover').hidden=count===0;
    if(count===0) $('setup').open=true;
}
$('reauth').onclick=()=>{ $('login').hidden=false; $('login').elements.username.focus(); };
async function refreshAccounts(){
    const ids=await (await api('xiaomi')).json();
    $('accounts').replaceChildren(...ids.map((id,i)=>new Option('Saved account '+(i+1),id)));
    event('Saved accounts '+ids.length);
    showAccountState(ids.length);
    return ids.length;
}
async function auth(form){
    if(cloudBusy)return;cloudBusy=true;
    try{
        setupStatus('Contacting Xiaomi…');
        const r=await controlFetch('xiaomi',{},{method:'POST',body:form});
        event('API POST xiaomi '+r.status);
        if(r.status===401){
            const data=await r.json();
            challengeType=data.captcha?'captcha':'verify';
            $('challenge').hidden=false;
            $('captcha').hidden=!data.captcha;
            if(data.captcha)$('captcha').src='data:image/jpeg;base64,'+data.captcha;
            $('hint').textContent=data.captcha?'Enter the CAPTCHA':(data.verify_email||data.verify_phone||'Enter verification code');
            setupStatus('Verification required');return;
        }
        if(!r.ok)throw new Error(cloudError(r)||'Xiaomi login failed ('+r.status+'). Do not repeatedly retry.');
        $('challenge').hidden=true; $('login').reset(); await refreshAccounts(); setupStatus('Signed in. Select your region and find cameras.');
        $('setup').open=true;
    }catch(e){setupStatus(e.message);}
    finally{cloudBusy=false;}
}
$('login').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams(new FormData(e.target));e.target.elements.password.value='';auth(data);};
$('challenge').onsubmit=e=>{e.preventDefault();const data=new URLSearchParams([[challengeType,$('code').value]]);$('code').value='';auth(data);};
$('discover').onsubmit=async e=>{
    e.preventDefault();if(cloudBusy)return;cloudBusy=true;$('devices').replaceChildren();setupStatus('Finding cameras…');
    try{
        const params=Object.fromEntries(new FormData(e.target));
        const data=await(await api('xiaomi',params)).json();
        event('Discovered cameras '+(data.sources||[]).length);
        for(const camera of data.sources||[]){
            const button=document.createElement('button');button.textContent=camera.name+' — '+camera.info;
            button.onclick=()=>selectCamera(camera.url);$('devices').append(button);
        }
        setupStatus('Select your camera.');
    }catch(e){setupStatus(e.message);}
    finally{cloudBusy=false;}
};
async function refreshPrepared(){
    if(!configured.has($('quality').value)){prepared=false;return;}
    const r=await api('homecam/prepare',{src:$('quality').value});
    prepared=(await r.json()).ready===true;
    $('prepare').textContent=prepared?'Refresh offline credentials (online)':'Prepare offline camera (online)';
}
$('prepare').onclick=async()=>{
    if(busy||cloudBusy)return;busy=true;cloudBusy=true;
    try{
        disconnect();
        if(!configured.has($('quality').value))throw new Error('Find and select a camera first.');
        setupStatus('Requesting Xiaomi connection credentials…');
        await api('homecam/prepare',{src:$('quality').value},{method:'POST'});
        await refreshPrepared();
        if(!prepared)throw new Error('Camera credentials not prepared.');
        setupStatus('Prepared. You can now turn off mobile data.');
        $('setup').open=false;
        connect();
    }catch(e){setupStatus(e.message);$('setup').open=true;}
    finally{busy=false;cloudBusy=false;}
};
async function selectCamera(source){
    if(busy)return;busy=true;
    try{
        const url=new URL(source);
        if(url.protocol!=='xiaomi:')throw new Error('Unexpected source');
        disconnect();
        await clearPreloads();
        for(const [name,quality] of [['homecam_hd','hd'],['homecam_sd','sd']]){
            url.searchParams.set('subtype',quality);
            await api('streams',{name,src:url.toString()},{method:'PUT'});
            configured.add(name);
        }
        event('Camera registered');
        $('setup').open=true;setupStatus('Camera saved. Tap Prepare offline camera while online.');$('warm').checked=false;
        $('quality').value='homecam_hd';await refreshPrepared();connect();
    }catch(e){setupStatus(e.message);}
    finally{busy=false;}
}
async function clearPreloads(){
    const active=await(await api('preload')).json();
    for(const name of ['homecam_hd','homecam_sd'])if(active[name])await api('preload',{src:name},{method:'DELETE'});
}
async function updatePreload(){
    if(busy)return;busy=true;
    try{
        const name=$('quality').value;
        if($('warm').checked&&(!configured.has(name)||!prepared))throw new Error('Prepare the camera first');
        const active=await(await api('preload')).json();
        for(const n of ['homecam_hd','homecam_sd'])if(active[n]&&(! $('warm').checked||n!==name))await api('preload',{src:n},{method:'DELETE'});
        if($('warm').checked&&!active[name])await api('preload',{src:name,video:'',audio:''},{method:'PUT'});
    }catch(e){$('warm').checked=false;status('Preload: '+e.message);}
    finally{busy=false;}
}
class HomeVideo extends VideoRTC {
    oninit(){super.oninit();this.video.muted=true;this.video.autoplay=true;}
    onconnect(){const ok=super.onconnect();if(ok){started=performance.now();lastFrame=started;lastMediaTime=-1;first=null;status('Connecting…');}return ok;}
    onopen(){const modes=super.onopen();this.onmessage.homecam=msg=>{
        if(this!==player)return;
        if(msg.type==='error'){
            const raw=String(msg.value);
            const kind=/offline credentials|local camera required/i.test(raw)?'offline credentials':/no such host|name resolution|dns/i.test(raw)?'dns':/no video/i.test(raw)?'no video':/no audio/i.test(raw)?'no audio':/timeout|deadline/i.test(raw)?'timeout':/cs2|tutk/i.test(raw)?'camera handshake':/https:|api\.io\.mi\.com/i.test(raw)?'cloud':/codec|unsupported media/i.test(raw)?'codec mismatch':/auth|token|login|sign/i.test(raw)?'authentication':/refused|unreachable|route/i.test(raw)?'network':/stream not found/i.test(raw)?'stream not found':'other';
            event('Stream error '+kind);
            status('Stream error: '+kind+' — open Diagnostics for details.');
        }
        if(msg.type==='mse'){modeUsed='MSE';event('MSE negotiated');}
    };return modes;}
    onpcvideo(video){super.onpcvideo(video);if(this.pcState===WebSocket.OPEN){modeUsed='WebRTC';event('WebRTC negotiated');}}
    onclose(){const ok=super.onclose();if(ok&&this===player)status('Disconnected; retrying…');return ok;}
}
customElements.define('homecam-video',HomeVideo);
function disconnect(){
    if(!player)return;
    const old=player;player=null;
    if(old.video.cancelVideoFrameCallback&&frameId)old.video.cancelVideoFrameCallback(frameId);
    clearTimeout(old.reconnectTID);clearTimeout(old.disconnectTID);
    old.ondisconnect();old.remove();frameId=0;
}
function gotFrame(p){
    if(player!==p)return;
    lastFrame=performance.now();
    if(first===null){first=lastFrame-started;event('First frame '+Math.round(first)+' ms');status('Live');}
}
function connect(){
    disconnect();
    const name=$('quality').value;
    if(!configured.has(name)){status('Add your Xiaomi camera in Camera setup.');$('setup').open=true;return;}
    if(!prepared){status('Offline credentials not prepared. Open Camera setup.');$('setup').open=true;return;}
    first=null;modeUsed='';started=lastFrame=performance.now();lastMediaTime=-1;
    const p=document.createElement('homecam-video');player=p;
    event('Connect '+(name==='homecam_hd'?'HD':'SD')+' '+$('mode').value);
    p.mode=$('mode').value;p.pcConfig={...p.pcConfig,iceServers:[]};p.background=false;p.visibilityCheck=false;
    p.RECONNECT_TIMEOUT=3000;
    $('view').replaceChildren(p);
    for(const type of ['playing','waiting','stalled','pause','ended'])p.video.addEventListener(type,()=>{if(verbose&&player===p)event('Player '+type);});
    p.video.addEventListener('playing',()=>{if(player===p&&!p.video.requestVideoFrameCallback)gotFrame(p);});
    p.video.addEventListener('error',()=>{if(player===p){event('Video error '+(p.video.error?.code||0));status('Playback error; try another mode or SD.');}});
    if(p.video.requestVideoFrameCallback){
        const cb=()=>{if(player!==p)return;gotFrame(p);frameId=p.video.requestVideoFrameCallback(cb);};
        frameId=p.video.requestVideoFrameCallback(cb);
    }
    p.src=endpoint('ws',{src:name});$('mute').textContent='Unmute';
}
$('retry').onclick=()=>{retryAt=performance.now();connect();};
$('quality').onchange=async()=>{if(busy)return;disconnect();await updatePreload();connect();};
$('mode').onchange=connect;
$('warm').onchange=updatePreload;
$('mute').onclick=()=>{if(!player)return;player.video.muted=!player.video.muted;player.play();$('mute').textContent=player.video.muted?'Unmute':'Mute';};
$('full').onclick=()=>{if(!player)return;const v=player.video;if(v.requestFullscreen)v.requestFullscreen().catch(()=>status('Use native video controls for full screen.'));else if(v.webkitEnterFullscreen)v.webkitEnterFullscreen();};
setInterval(async()=>{
    const p=player;if(!p)return;const v=p.video;
    if(!v.requestVideoFrameCallback&&v.currentTime!==lastMediaTime&&v.readyState>=2){lastMediaTime=v.currentTime;gotFrame(p);}
    const q=v.getVideoPlaybackQuality?.();
    let stats=(modeUsed||p.mode)+' · '+(v.videoWidth?v.videoWidth+'×'+v.videoHeight:'no frame')+' · first frame: '+(first===null?'—':Math.round(first)+' ms')+(q?' · dropped '+q.droppedVideoFrames+'/'+q.totalVideoFrames:'');
    if(p.pc?.connectionState==='connected'){
        try{const report=await p.pc.getStats();report.forEach(x=>{if(x.type==='inbound-rtp'&&(x.kind==='video'||x.mediaType==='video'))stats+=' · '+Math.round(x.jitter*1000||0)+' ms jitter · '+(x.packetsLost||0)+' lost';});}catch{}
    }
    if(player!==p)return;$('stats').textContent=stats;
    if(!document.hidden&&(first===null||!v.paused)&&performance.now()-lastFrame>12000&&performance.now()-retryAt>15000){event('Frame timeout; reconnecting');retryAt=performance.now();connect();}
},1000);
let initializing=false;
window.homecamStart=async()=>{
    if(initializing||window.homecamReady)return;
    initializing=true;
    try{
        const streams=await(await api('streams')).json();configured=new Set(Object.keys(streams));
        const pre=await(await api('preload')).json();
        if(pre.homecam_sd)$('quality').value='homecam_sd';
        $('warm').checked=!!pre[$('quality').value];
        await refreshAccounts();await refreshPrepared();connect();
        window.homecamReady=true;
    }catch(e){status(e.message);$('setup').open=true;}
    finally{initializing=false;}
};
