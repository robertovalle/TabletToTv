// Run after compiling: node test/smoke.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync('public/app.js', 'utf8');
function node() {
  return {
    handlers: {}, textContent: '', value: '', disabled: false, children: [], attrs: {},
    classList: { toggle() {} }, setAttribute(k,v) { this.attrs[k]=v; },
    addEventListener(k,f) { this.handlers[k]=f; }, appendChild(child) { this.children.push(child); },
    load() { this.loaded=true; }, fire(k) { this.handlers[k]?.({preventDefault(){}}); }
  };
}
function browser(mode) {
  const ids = ['status','video','cast','media-form','media-url','site-form','site-url','ipad','android','steps','capability'];
  const e = Object.fromEntries(ids.map(id => [id,node()]));
  let picked=0, opened;
  if (mode==='airplay') e.video.webkitShowPlaybackTargetPicker=()=>picked++;
  if (mode==='remote') e.video.remote={state:'disconnected',addEventListener(){},prompt(){picked++;return Promise.resolve()}};
  const ctx={URL,console,document:{getElementById:id=>e[id],createElement:()=>node()},navigator:{userAgent:'iPad',platform:'MacIntel',maxTouchPoints:5},location:{protocol:'https:'},window:{open:(...args)=>{opened=args},isSecureContext:true}};
  vm.createContext(ctx); vm.runInContext(source,ctx);
  return {e,get picked(){return picked},get opened(){return opened}};
}
for (const mode of ['airplay','remote','mirror']) {
  const app=browser(mode), e=app.e;
  assert.equal(e.ipad.attrs['aria-pressed'],'true');
  assert.equal(e.cast.disabled,true);
  e['media-url'].value='https://example.com/movie.mp4'; e['media-form'].fire('submit');
  assert.equal(e.video.src,'https://example.com/movie.mp4');
  assert.equal(e.video.loaded,true);
  assert.equal(e.cast.disabled,mode==='mirror');
  e.cast.fire('click'); assert.equal(app.picked,mode==='mirror'?0:1);
  e.android.fire('click'); assert.equal(e.android.attrs['aria-pressed'],'true');
  e['media-url'].value='javascript:alert(1)';e['media-form'].fire('submit');
  assert.match(e.status.textContent,/HTTP or HTTPS/);
  e['media-url'].value='http://example.com/movie.mp4'; e['media-form'].fire('submit'); assert.match(e.status.textContent,/HTTPS video URL/);
  e['site-url'].value='https://example.com/';e['site-form'].fire('submit');assert.equal(app.opened[0],'https://example.com/');
  console.log(`${mode}: passed`);
}
