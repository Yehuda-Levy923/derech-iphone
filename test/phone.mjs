import {spawn} from 'node:child_process';import http from 'node:http';import fs from 'node:fs';import path from 'node:path';
import {answer} from '../relay/index.ts';
const T={'.html':'text/html','.js':'text/javascript','.css':'text/css','.json':'application/json','.wasm':'application/wasm','.png':'image/png','.webmanifest':'application/manifest+json'};
http.createServer(async(q,r)=>{const u=decodeURIComponent(q.url.split('?')[0]);
 if(u==='/positions'||u==='/arrivals'){const a=await answer(new Request('http://x'+q.url));r.writeHead(a.status,Object.fromEntries(a.headers));return r.end(Buffer.from(await a.arrayBuffer()));}
 const f=path.join('dist',u.endsWith('/')?'index.html':u);let b;try{b=fs.readFileSync(f)}catch{r.writeHead(404);return r.end()}
 if(u.endsWith('js/config.js'))b=Buffer.from("export const RELAY='http://localhost:8123';");
 r.writeHead(200,{'content-type':T[path.extname(f)]||'application/octet-stream','content-length':b.length});r.end(b)}).listen(8123);
const d=spawn('safaridriver',['-p','4455'],{stdio:'inherit'});await new Promise(r=>setTimeout(r,2500));
const c=async(m,u,b)=>{const r=await fetch('http://localhost:4455'+u,{method:m,headers:{'content-type':'application/json'},body:b?JSON.stringify(b):undefined});const j=await r.json();if(j.value?.error)throw new Error(j.value.error+': '+j.value.message);return j.value};
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
let S;for(let i=0;i<5&&!S;i++)try{S=await c('POST','/session',{capabilities:{alwaysMatch:{browserName:'safari',platformName:'iOS','safari:useSimulator':true,'safari:deviceUDID':process.env.UDID}}})}catch(e){console.log(e.message);await sleep(8000)}
console.log(JSON.stringify(S.capabilities));const u='/session/'+S.sessionId;
const js=(f,...a)=>c('POST',u+'/execute/async',{script:`const cb=arguments[arguments.length-1];Promise.resolve().then(()=>(${f})(...[].slice.call(arguments,0,-1))).then(v=>cb(v===undefined?null:v),e=>cb({ERR:String(e)}));`,args:a});
const wait=async(f,ms=40000)=>{const t=Date.now();for(;;){const v=await js(f);if(v&&!v.ERR)return Date.now()-t;if(Date.now()-t>ms)throw new Error('timeout '+f+JSON.stringify(v));await sleep(200)}};
const shot=async n=>fs.writeFileSync('shots/'+n+'.png',Buffer.from(await c('GET',u+'/screenshot'),'base64'));
const click=t=>js(t=>{const e=[...document.querySelectorAll('button,a')].filter(e=>e.offsetParent&&(e.innerText.includes(t)||e.getAttribute('aria-label')===t));e[0]?.click();return e.length},t);
try{await c('POST',u+'/timeouts',{script:30000});
await c('POST',u+'/url',{url:'http://localhost:8123/'});await sleep(3000);await shot('1-first');
console.log('photon',JSON.stringify(await js(async()=>{const r=await fetch('https://photon.komoot.io/api/?q=dizengoff%2050&limit=2&bbox=34.2,29.4,35.95,33.45');return r.status+(await r.text()).slice(0,500)})));
console.log('walk',JSON.stringify(await js(async()=>{const r=await fetch('https://routing.openstreetmap.de/routed-foot/route/v1/driving/34.783261,32.046238;34.784605,32.046861?overview=full&geometries=polyline');return r.status})));
await click('Use it here');console.log('timetable ms',await wait(()=>!!document.querySelector('.tabs'),60000));await sleep(1500);await shot('2-home');
console.log(await js(()=>innerWidth+'x'+innerHeight+' '+navigator.userAgent+' wake:'+('wakeLock' in navigator)+' audio:'+('audioSession' in navigator)+' '+performance.getEntriesByType('resource').map(e=>e.name.split('/').pop()).join(' ')));
await js(()=>{const P={latitude:32.08,longitude:34.78,accuracy:20,speed:null,heading:null};navigator.geolocation.watchPosition=f=>{setTimeout(()=>f({coords:P,timestamp:Date.now()}),50);return 1};navigator.geolocation.clearWatch=()=>{}});
const type=t=>js(t=>{const e=[...document.querySelectorAll('input')].filter(e=>e.offsetParent).pop();e.value=t;e.dispatchEvent(new Event('input'));return 1},t);
await type('dizengoff 50');await sleep(3500);await shot('3-address');
await type('jerusalem central');await wait(()=>!!document.querySelector('.list .item .stop'));await sleep(300);await js(()=>document.querySelector('.list .item .stop').closest('button').click());
console.log('result ms',await wait(()=>!!document.querySelector('.result')));await sleep(6000);await shot('4-results');
console.log((await js(()=>document.querySelector('.list:not([hidden])')?.innerText||document.body.innerText)).slice(0,700));
await js(()=>document.querySelector('.result').click());await wait(()=>!!document.querySelector('.leg'));await sleep(3500);await shot('5-trip');
await js(()=>{[...document.querySelectorAll('.list')].pop().scrollTop=99999});await sleep(3000);await shot('6-map');
await click('Back');await sleep(500);await click('Map');await sleep(5000);await shot('7-buses');
await click('Route');await sleep(800);await wait(()=>!!document.querySelector('.result'));await click('Start ride');await sleep(2500);await shot('8-ride');
await js(()=>{document.querySelector('.alarm .button')?.click();return 1});await sleep(600);await shot('9-ride');
console.log(await js(()=>document.body.innerText.slice(0,300)));
}catch(e){console.log('FAIL',e.message);await shot('fail').catch(()=>{})}
await c('DELETE',u).catch(()=>{});d.kill();process.exit(0);
