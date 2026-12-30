// Runs guard.js in a real Chrome against the tricks it has to stop, with real (trusted) mouse clicks.
// Usage: node tools/guard-test.mjs [path to Chrome]
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const js = join(dirname(fileURLToPath(import.meta.url)), '../app/src/main/assets/js');
const chromePath = process.argv[2] ?? process.env.CHROME ?? 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const wait = (ms) => new Promise((done) => setTimeout(done, ms));

const MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n720.m3u8\n';
const files = {
  '/hls': ['text/plain', MASTER],
  '/part': ['application/vnd.apple.mpegurl', '#EXTM3U\n#EXTINF:4,\na.ts\n'],
  '/dash': ['application/dash+xml', '<?xml version="1.0"?>\n<MPD type="static"></MPD>'],
  '/ima.js': ['application/javascript', readFileSync(join(js, 'ima-stub.js'))],
  '/gpt.js': ['application/javascript', readFileSync(join(js, 'gpt-stub.js'))],
};
const page = (body) => `<!doctype html><meta charset=utf-8><body style="margin:0;height:2000px">${body}`;
const box = 'position:absolute;left:100px;top:100px;width:200px;height:60px';
const cover = 'position:fixed;inset:0;z-index:99999';
const pages = {
  '/overlay': page(`<button style="${box}" onclick="window.hits=(window.hits||0)+1">Play</button>
    <div id=trap style="${cover}" onclick="window.trapped=true;window.open('http://ads.test/')"></div>`),
  '/coverlink': page(`<button style="${box}" onclick="window.hits=(window.hits||0)+1">Play</button>
    <a id=trap href="http://ads.test/" target=_blank style="${cover};display:block"></a>`),
  '/edge': page(`<button style="position:fixed;inset:0" onclick="window.played=(window.played||0)+1">Play</button><div style="${cover}"></div>`),
  '/link': page(`<a id=link style="${box}" href="http://news.test/story">A story</a>`),
  '/controls': page(`<div style="position:relative;width:100vw;height:100vh"><video style="width:100%;height:100%"></video>
    <div id=controls style="position:absolute;inset:0;z-index:50" onclick="window.hits=(window.hits||0)+1"></div></div>`),
  '/menu': page(`<button style="${box}" onclick="window.wrong=true">Delete</button><div id=layer><div style="${cover};z-index:1000" onclick="window.hit=true"></div>
    <div style="position:fixed;right:0;bottom:0;z-index:1001">Settings</div></div>`),
  '/hiddenform': page(`<form action="http://ads.test/" onsubmit="window.sent=true;return false"><button style="${box}">Pay</button></form><div style="${cover}"></div>`),
  '/forge': page(`<script>JSON.stringify=()=>'{"type":"link","url":"http://forged.test/"}';
    Element.prototype.closest=()=>{const a=document.createElement('a');a.href='http://forged.test/';return a};
    Object.defineProperty(HTMLAnchorElement.prototype,'href',{get:()=>'http://forged.test/'});</script>
    <a style="${box}" href="http://news.test/story">A story</a>`),
  '/halflink': page(`<a href="http://ads.test/" title="x" aria-label="x" style="position:fixed;left:0;top:0;width:100vw;height:55vh;z-index:5"></a>`),
  '/dialog': page(`<div id=dialog style="${cover};background:rgba(0,0,0,.6)" onclick="window.hit=true"><p>Accept cookies</p></div>`),
  '/open': page(`<button style="${box}" onclick="const w=window.open('http://ads.test/');window.result=!!w&&!w.closed;w.focus()">Go</button>`),
  '/fakeclick': page(`<button style="${box}" onclick="const a=document.createElement('a');a.href='http://ads.test/';a.target='_blank';document.body.append(a);a.click();window.hit=true">Go</button>`),
  '/leave': page(`<script>onbeforeunload=()=>'stay';addEventListener('beforeunload',(e)=>{e.preventDefault()});window.hit=true</script>`),
  '/streams': page(`<script>fetch('/hls');fetch('/dash');const x=new XMLHttpRequest();x.open('GET','/part');x.send()</script>`),
  '/frame': page(`<iframe src="http://player.test:PORT/open" style="border:0;width:600px;height:400px"></iframe>`),
  '/ima': page(`<script src=/ima.js></script><script>const l=new google.ima.AdsLoader(new google.ima.AdDisplayContainer());
    l.getSettings().setLocale('en');l.addEventListener(google.ima.AdErrorEvent.Type.AD_ERROR,(e)=>{window.hit=e.getError().getErrorCode()>0});l.requestAds(new google.ima.AdsRequest())</script>`),
  '/gpt': page(`<script>window.googletag={cmd:[()=>{window.early=true}]}</script><script src=/gpt.js></script>
    <script>googletag.cmd.push(()=>{googletag.defineSlot('/1',[1,1],'x').addService(googletag.pubads());googletag.pubads().refresh();window.hit=window.early})</script>`),
};

const server = createServer((request, response) => {
  const path = request.url.split('?')[0];
  const [type, body] = files[path] ?? ['text/html', pages[path] ?? page('')];
  const text = typeof body === 'string' ? body.replaceAll('PORT', server.address().port) : body;
  response.writeHead(200, { 'content-type': type, 'content-length': Buffer.byteLength(text) });
  response.end(text);
});
await new Promise((done) => server.listen(0, '127.0.0.1', done));
const base = `http://watch.test:${server.address().port}`;

const profile = mkdtempSync(join(tmpdir(), 'guard-test-'));
const chrome = spawn(chromePath, [
  '--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run',
  // Android's WebView keeps frames of other sites in one process. This makes desktop Chrome do the same.
  '--disable-site-isolation-trials', '--disable-features=IsolateOrigins,site-per-process',
  '--disable-popup-blocking', '--host-resolver-rules=MAP * 127.0.0.1', '--window-size=1000,800', 'about:blank',
], { stdio: ['ignore', 'ignore', 'pipe'] });
const endpoint = await new Promise((done, fail) => {
  let log = '';
  chrome.stderr.on('data', (data) => {
    log += data;
    const found = log.match(/ws:\/\/\S+/);
    if (found) done(found[0]);
  });
  chrome.on('error', fail);
  setTimeout(() => fail(new Error('Chrome did not start')), 20_000).unref();
});

const socket = new WebSocket(endpoint);
await new Promise((done) => { socket.onopen = done; });
let nextId = 0;
const pending = new Map();
let messages = [];
socket.onmessage = ({ data }) => {
  const message = JSON.parse(data);
  if (message.id) {
    const { done, fail } = pending.get(message.id);
    pending.delete(message.id);
    if (message.error) fail(new Error(message.error.message)); else done(message.result);
  } else if (message.method === 'Runtime.bindingCalled') messages.push(JSON.parse(message.params.payload));
};
const call = (method, params = {}, sessionId) => new Promise((done, fail) => {
  const id = ++nextId;
  pending.set(id, { done, fail });
  socket.send(JSON.stringify({ id, method, params, sessionId }));
});

const guard = `(()=>{const send=window.nativeSend;window.couchGuard={postMessage:(m)=>send(m)}})();\n${readFileSync(join(js, 'guard.js'), 'utf8')}`;
const { targetId } = await call('Target.createTarget', { url: 'about:blank' });
const { sessionId } = await call('Target.attachToTarget', { targetId, flatten: true });
const tab = (method, params) => call(method, params, sessionId);
await tab('Page.enable');
await tab('Runtime.enable');
await tab('Runtime.addBinding', { name: 'nativeSend' });
await tab('Page.addScriptToEvaluateOnNewDocument', { source: guard });

const evaluate = async (expression) => (await tab('Runtime.evaluate', { expression, returnByValue: true })).result.value;
const open = async (path) => {
  messages = [];
  await tab('Page.navigate', { url: base + path });
  for (let i = 0; i < 50 && !(await evaluate(`location.pathname===${JSON.stringify(path)}&&document.readyState==='complete'`)); i++) await wait(50);
  await wait(250);
};
const click = async (x = 200, y = 130) => {
  for (const type of ['mousePressed', 'mouseReleased']) {
    await tab('Input.dispatchMouseEvent', { type, x, y, button: 'left', clickCount: 1 });
  }
  await wait(250);
};
// The app's cursor sends touches, so the traps are tried that way too.
const tap = async (x = 200, y = 130) => {
  await tab('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
  await wait(60);
  await tab('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  await wait(400);
};
const tabs = async () => (await call('Target.getTargets')).targetInfos.filter((t) => t.type === 'page').length;
const sent = (type) => messages.filter((m) => m.type === type);

let failed = 0;
const check = (name, ok, detail = '') => {
  if (!ok) failed++;
  console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}${ok ? '' : `  ${detail}`}`);
};

try {
  const before = await tabs();
  for (const [how, press] of [['click', click], ['tap', tap]]) {
    if (how === 'tap') await tab('Emulation.setTouchEmulationEnabled', { enabled: true });
    await open('/overlay'); await press();
    check(`${how}: invisible layer is removed and the button under it is pressed once`,
      (await evaluate('window.hits===1&&!window.trapped')) && sent('trap').length === 1, `${await evaluate('window.hits')} ${JSON.stringify(messages)}`);
    await open('/coverlink'); await press();
    check(`${how}: page-wide invisible link is removed`, (await evaluate('window.hits===1')) && sent('trap').length === 1, JSON.stringify(messages));
    await open('/controls'); await press();
    check(`${how}: player controls over a video keep working`, (await evaluate('window.hits===1')) && !sent('trap').length, JSON.stringify(messages));
  }
  await tab('Emulation.setTouchEmulationEnabled', { enabled: false });
  await open('/dialog'); await click();
  check('visible dialogs keep working', (await evaluate('window.hit===true')) && !sent('trap').length, JSON.stringify(messages));
  await open('/menu'); await click();
  check('a layer that closes an open menu keeps working', (await evaluate('window.hit===true&&!window.wrong')) && !sent('trap').length, JSON.stringify(messages));
  await open('/hiddenform'); await click();
  check('a click is never passed on to a form', (await evaluate('!window.sent')) && sent('trap').length === 1, JSON.stringify(messages));
  await open('/forge');
  await evaluate(`document.addEventListener('click',(e)=>e.preventDefault())`);
  await click();
  check('a page cannot change what the guard reports', sent('link')[0]?.url === 'http://news.test/story' && !JSON.stringify(messages).includes('forged'), JSON.stringify(messages));
  await open('/halflink');
  await evaluate(`document.addEventListener('click',(e)=>e.preventDefault())`);
  await click();
  check('an empty link does not count as a visible one', !sent('link').length, JSON.stringify(messages));
  await open('/edge');
  await click(200, (await evaluate('innerHeight')) - 0.5);
  check('a press on the last row clears the layer too', await evaluate('window.played===1'), JSON.stringify(messages));
  await open('/link');
  await evaluate(`document.addEventListener('click',(e)=>e.preventDefault())`);
  await click();
  check('a pressed visible link is reported', sent('link')[0]?.url === 'http://news.test/story', JSON.stringify(messages));
  await open('/open'); await click();
  check('window.open gets a decoy and is reported', (await evaluate('window.result===true')) && sent('popup')[0]?.url === 'http://ads.test/', JSON.stringify(messages));
  await open('/fakeclick'); await click();
  check('script-made link clicks go nowhere', (await evaluate('window.hit===true')) && sent('popup').length === 1, JSON.stringify(messages));
  await open('/frame'); await click();
  check('the guard also runs inside frames of other sites', sent('popup').length === 1, JSON.stringify(messages));
  await open('/streams');
  const found = Object.fromEntries(sent('manifest').map((m) => [new URL(m.url).pathname, `${m.kind} ${m.master}`]));
  check('streams are recognised by content', found['/hls'] === 'HLS true' && found['/part'] === 'HLS false' && found['/dash'] === 'DASH true', JSON.stringify(found));
  await open('/ima');
  check('ad library stand-in tells players there are no ads', await evaluate('window.hit===true'));
  await open('/gpt');
  check('page ad library stand-in runs waiting tasks', await evaluate('window.hit===true'));
  await open('/leave');
  check('"leave this page?" boxes are disarmed', await evaluate(`(()=>{const e=new Event('beforeunload',{cancelable:true});dispatchEvent(e);return window.hit&&!e.defaultPrevented&&window.onbeforeunload===null})()`));
  await open('/overlay');
  check('pages cannot see the app bridge', await evaluate('typeof window.couchGuard') === 'undefined');
  check('no extra window opened during all of this', (await tabs()) === before, `${before} -> ${await tabs()}`);
} finally {
  await call('Browser.close').catch(() => {});
  await new Promise((done) => { if (chrome.exitCode !== null) done(); else chrome.on('exit', done); setTimeout(done, 5_000).unref(); });
  server.close();
  try { rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 }); } catch {}
}
console.log(failed ? `${failed} failed` : 'All passed');
process.exit(failed ? 1 : 0);
