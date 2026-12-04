const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');

const script = readFileSync(join(__dirname, '../../main/resources/static/archives.js'), 'utf8');
const tick = () => new Promise(resolve => setImmediate(resolve));
const saved = {provider:'melo', preset:'melo:default', narrator:{provider:'melo', preset:'melo:default'}, fps:20};

function archive(fetchResult) {
  let page;
  const requests = [];
  vm.runInNewContext(script, {
    window:{addEventListener(){}}, document:{addEventListener:(_, init)=>init()},
    Alpine:{data:(_, create)=>{page=create();}}, location:{pathname:'/archives'}, URLSearchParams,
    clearTimeout(){}, setTimeout(){},
    async fetch(url) {
      const provider = new URL(url, 'http://localhost').searchParams.get('provider');
      requests.push(provider || 'video');
      const result = await fetchResult(provider);
      return {ok:true, json:async()=>result};
    }
  });
  Object.assign(page, {selectedId:'run',data:{steps:[]},$refs:{},$nextTick:fn=>fn()});
  return {page,requests};
}

function choices(provider) {
  const preset = provider==='melo' ? 'melo:default' : provider+':voice';
  return {provider,available:true,presets:[preset],labels:{}};
}

test('each entry into an editable archive detects once for both roles and preserves other video settings', async()=>{
  let engine='qwen3-tts';
  const {page,requests}=archive(provider=>provider ? choices(engine) : {status:'ready',settings:saved});
  page.selectTab('video');
  await tick();
  assert.equal(page.videoDraft.provider,engine);
  assert.equal(page.videoDraft.narrator.provider,engine);
  page.videoDraft.fps=15;
  page.selectTab('replay');
  engine='cosyvoice';
  page.selectTab('video');
  await tick();
  assert.equal(page.videoDraft.provider,engine);
  assert.equal(page.videoDraft.narrator.preset,'cosyvoice:voice');
  assert.equal(page.videoDraft.fps,15);
  assert.deepEqual(requests,['video','auto','video','auto']);
});

test('entering and polling a rendering job uses its pinned voices', async()=>{
  const {page,requests}=archive(provider=>provider ? choices('melo') : {status:'rendering',settings:saved});
  page.selectTab('video');
  await tick();
  await page.pollVideo('run');
  assert.equal(page.videoDraft.provider,'melo');
  assert.equal(page.videoDraft.narrator.preset,'melo:default');
  assert.deepEqual(requests,['video','melo','video']);
});

test('a manual role change while reading the job wins over entry detection', async()=>{
  let release;
  const {page,requests}=archive(provider=>provider ? choices(provider==='auto'?'qwen3-tts':provider) :
    new Promise(resolve=>{release=resolve;}));
  page.videoDraft=structuredClone(saved);
  page.selectTab('video');
  page.videoDraft.narrator.provider='cosyvoice';
  await page.loadVoices('narrator');
  release({status:'failed',settings:saved});
  await tick();
  assert.equal(page.videoDraft.narrator.preset,'cosyvoice:voice');
  assert.equal(page.videoDraft.provider,'qwen3-tts');
  assert.deepEqual(requests,['video','cosyvoice','auto']);
});

test('video progress counts actual work and reserves 100% for the published movie',()=>{
  const {page}=archive(()=>({}));
  assert.equal(page.progressPercent({status:'queued'}),0);
  assert.equal(page.progressPercent({status:'rendering'}),null);
  for(const [stage,completed,expected] of [['audio',2,18],['video',2,63],['mux',0,90]]){
    assert.equal(page.progressPercent({status:'rendering',progress:{stage,completed,total:5}}),expected);
  }
  assert.equal(page.progressPercent({status:'ready'}),100);
});
