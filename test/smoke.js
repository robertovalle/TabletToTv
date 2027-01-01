// Run after compiling: node test/smoke.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync('public/app.js', 'utf8');
const ids = [...fs.readFileSync('public/index.html','utf8').matchAll(/\bid="([^"]+)"/g)].map(m=>m[1]);
function node() {
  return {
    handlers: {}, textContent: '', value: '', disabled: false, children: [], attrs: {},
    classList: { toggle() {} }, setAttribute(k,v) { this.attrs[k]=v; },
    addEventListener(k,f) { this.handlers[k]=f; }, appendChild(child) { this.children.push(child); },
    load() { this.loaded=true; this.currentTime=0; }, pause(){this.paused=true;},
    fire(k) { this.handlers[k]?.({preventDefault(){}}); }
  };
}
function googleMock(win, failLoad=false) {
  const g={session:null, player:null, controller:null, request:null, options:null, calls:[], state:'NOT_CONNECTED'};
  const events={};
  const changed=()=>g.controller?.handlers.change?.();
  const ctx={
    getCastState:()=>g.state, getCurrentSession:()=>g.session,
    setOptions:o=>g.options=o, addEventListener:(type,fn)=>events[type]=fn,
    requestSession(){g.calls.push('requestSession');g.state='CONNECTED';g.session={loadMedia(request){g.request=request;if(failLoad)return Promise.reject(new Error('unsupported'));Object.assign(g.player,{isMediaLoaded:true,isPaused:false,canPause:true,canSeek:true,canControlVolume:true,playerState:'PLAYING',duration:120,currentTime:request.currentTime,volumeLevel:0.6});changed();return Promise.resolve()}};events.session?.();return Promise.resolve()},
    endCurrentSession(stop){g.calls.push(['disconnect',stop]);g.session=null;g.state='NOT_CONNECTED';events.session?.()}
  };
  class RemotePlayer {constructor(){Object.assign(this,{isMediaLoaded:false,isPaused:true,canPause:false,canSeek:false,canControlVolume:false,duration:0,currentTime:0,volumeLevel:0.5});g.player=this}}
  class RemotePlayerController {
    constructor(player){this.player=player;this.handlers={};g.controller=this;}
    addEventListener(type,fn){this.handlers[type]=fn;}
    playOrPause(){g.calls.push('play');this.player.isPaused=!this.player.isPaused;this.player.playerState=this.player.isPaused?'PAUSED':'PLAYING';changed()}
    seek(){g.calls.push(['seek',this.player.currentTime]);changed()}
    setVolumeLevel(){g.calls.push(['volume',this.player.volumeLevel]);changed()}
    muteOrUnmute(){g.calls.push('mute');this.player.isMuted=!this.player.isMuted;changed()}
  }
  win.cast={framework:{CastContext:{getInstance:()=>ctx},RemotePlayer,RemotePlayerController,CastContextEventType:{CAST_STATE_CHANGED:'cast',SESSION_STATE_CHANGED:'session'},RemotePlayerEventType:{ANY_CHANGE:'change'}}};
  win.chrome={cast:{media:{DEFAULT_MEDIA_RECEIVER_APP_ID:'CC1AD845',MediaInfo:class{constructor(id,type){this.contentId=id;this.contentType=type}},LoadRequest:class{constructor(media){this.media=media}}},AutoJoinPolicy:{TAB_AND_ORIGIN_SCOPED:'tab_and_origin_scoped'}}};
  g.changed=changed;g.events=events;return g;
}
function browser(mode, secure=true, failLoad=false) {
  const e=Object.fromEntries(ids.map(id=>[id,node()]));
  e['media-type'].value='auto';
  let picked=0, opened;
  const win={open:(...args)=>{opened=args},isSecureContext:secure};
  const g=mode==='google'?googleMock(win,failLoad):null;
  if(mode==='airplay') e.video.webkitShowPlaybackTargetPicker=()=>picked++;
  if(mode==='remote') e.video.remote={state:'disconnected',addEventListener(){},prompt(){picked++;return Promise.resolve()}};
  const desktop=mode==='google'||mode==='desktop-no-sdk';
  const ua=desktop?'Macintosh; Chrome/140':'iPad';
  const head=node();
  const ctx={URL,console,document:{head,getElementById:id=>e[id],createElement:()=>node()},navigator:{userAgent:ua,platform:'MacIntel',maxTouchPoints:desktop?0:5},location:{protocol:secure?'https:':'http:'},window:win};
  vm.createContext(ctx);vm.runInContext(source,ctx);
  return {e,g,head,win,get picked(){return picked},get opened(){return opened}};
}
function load(e,url='https://example.com/movie.mp4') {e['media-url'].value=url;e['media-form'].fire('submit');}
const tick=()=>new Promise(resolve=>setImmediate(resolve));
async function run(){
  for(const mode of ['airplay','remote','mirror']) {
    const app=browser(mode),e=app.e;
    assert.equal(e.ipad.attrs['aria-pressed'],'true');
    assert.equal(e['google-cast'].disabled,true);
    assert.match(e['google-status'].textContent,/not supported on iPad/);
    assert.equal(e.cast.disabled,true);load(e);
    assert.equal(e.video.src,'https://example.com/movie.mp4');assert.equal(e.video.loaded,true);
    assert.equal(e.cast.disabled,mode==='mirror');e.cast.fire('click');assert.equal(app.picked,mode==='mirror'?0:1);
    e.android.fire('click');assert.equal(e.android.attrs['aria-pressed'],'true');
    load(e,'javascript:alert(1)');assert.match(e.status.textContent,/HTTP or HTTPS/);
    load(e,'http://example.com/movie.mp4');assert.match(e.status.textContent,/HTTPS video URL/);
    e['site-url'].value='https://example.com/';e['site-form'].fire('submit');assert.equal(app.opened[0],'https://example.com/');
    console.log(`${mode}: passed`);
  }
  const app=browser('google'),{e,g}=app;
  assert.equal(e.desktop.attrs['aria-pressed'],'true');
  assert.equal(g.options.receiverApplicationId,'CC1AD845');
  assert.equal(e['google-cast'].disabled,true);
  load(e,'https://example.com/stream.m3u8?x=1');e.video.currentTime=7;
  assert.equal(e['google-cast'].disabled,false);
  e['google-cast'].fire('click');await tick();
  assert.equal(g.request.media.contentType,'application/x-mpegURL');assert.equal(g.request.currentTime,7);assert.equal(g.request.autoplay,true);assert.equal(e.video.paused,true);
  assert.equal(e['remote-panel'].hidden,false);assert.equal(e['remote-play'].textContent,'Pause');assert.equal(e['remote-time'].textContent,'0:07 / 2:00');
  e['remote-play'].fire('click');assert.equal(e['remote-play'].textContent,'Play');
  g.player.isPaused=false;g.player.playerState='PLAYING';g.player.currentTime=42;g.changed();assert.equal(e['remote-play'].textContent,'Pause');assert.equal(e['remote-time'].textContent,'0:42 / 2:00');
  e['remote-back'].fire('click');assert.deepEqual(g.calls.at(-1),['seek',32]);
  e['remote-forward'].fire('click');assert.deepEqual(g.calls.at(-1),['seek',42]);
  e['remote-seek'].value='100';e['remote-seek'].fire('input');e['remote-seek'].fire('change');assert.deepEqual(g.calls.at(-1),['seek',100]);
  e['remote-volume'].value='35';e['remote-volume'].fire('input');e['remote-volume'].fire('change');assert.deepEqual(g.calls.at(-1),['volume',0.35]);
  e['remote-mute'].fire('click');assert.equal(e['remote-mute'].textContent,'Unmute');
  load(e,'https://example.com/other.mpd'); e['google-cast'].fire('click');await tick();assert.equal(g.request.media.contentType,'application/dash+xml');assert.equal(g.calls.filter(x=>x==='requestSession').length,1);
  e['remote-disconnect'].fire('click');assert.equal(e['remote-panel'].hidden,true);assert.deepEqual(g.calls.at(-1),['disconnect',true]);
  console.log('Google Cast SDK, media loading, playback synchronization, seek, volume and disconnect: passed');
  const insecure=browser('google',false);assert.equal(insecure.g.options,null);assert.match(insecure.e['google-status'].textContent,/requires HTTPS/);
  const rejected=browser('google',true,true);load(rejected.e);rejected.e['google-cast'].fire('click');await tick();assert.match(rejected.e.status.textContent,/could not connect or play/);assert.equal(rejected.e['google-cast'].disabled,false);
  const noSdk=browser('desktop-no-sdk');assert.equal(noSdk.head.children[0].src,'https://www.gstatic.com/cv/js/sender/v1/cast_sender.js?loadCastFramework=1');
  noSdk.win.__onGCastApiAvailable(false);assert.match(noSdk.e['google-status'].textContent,/unavailable/);assert.equal(noSdk.e['google-cast'].disabled,true);
  console.log('Insecure origin, SDK unavailable and failed receiver load: passed');
}
run().catch(error=>{console.error(error);process.exitCode=1;});
