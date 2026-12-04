const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const protocol = readFileSync(join(__dirname, '../../main/resources/static/protocol.js'), 'utf8');

test('the invitation resolves the handbook on the entry used by the browser', () => {
  for (const [page, guide] of [
    ['http://127.0.0.1:8766/', 'http://127.0.0.1:8766/api/agent/AGENT.md'],
    ['http://[::1]:25123/watch', 'http://[::1]:25123/api/agent/AGENT.md'],
    ['https://sky.example/index.html', 'https://sky.example/api/agent/AGENT.md'],
    ['https://sky.example:9443/astro/watch/?resume=1#sky', 'https://sky.example:9443/astro/api/agent/AGENT.md'],
    ['https://sky.example:9443/astro/observe?from=watch', 'https://sky.example:9443/astro/api/agent/AGENT.md'],
    ['https://sky.example/astro/', 'https://sky.example/astro/api/agent/AGENT.md'],
  ]) {
    const context = vm.createContext({location: new URL(page)});
    vm.runInContext(protocol, context);
    const [, request, header] = context.observationPrompt('test-invite','game').split('\n');
    assert.equal(request, 'GET ' + guide);
    assert.equal(header, 'Authorization: Bearer test-invite');
  }
});

test('only the selected open game can supply the invitation shown or copied', async () => {
  const pending = new Map(), copied = [];
  const context = vm.createContext({
    location: new URL('https://sky.example/watch'),
    fetch: (url, options) => {
      assert.equal(options.method, 'POST');
      return new Promise(resolve => pending.set(url, resolve));
    },
    navigator: {clipboard: {writeText: async text => copied.push(text)}}
  });
  vm.runInContext(protocol, context);
  const controls = context.matchInvitation();
  controls.platformKey='chosen';
  controls.gameId = '';
  await controls.copyInvite();
  assert.equal(pending.size, 0);
  controls.gameId = 'old';
  const previous = controls.copyInvite();
  controls.clearInvitation();
  controls.gameId = 'new';
  const selected = controls.copyInvite();
  const ok = apiKey => ({ok:true,status:200,json:async () => ({apiKey})});
  pending.get('/api/watch/games/new/invite')(ok('new-key'));
  await selected;
  pending.get('/api/watch/games/old/invite')(ok('old-key'));
  await previous;
  assert.deepEqual(copied, [context.observationPrompt('new-key','new')]);
  assert.equal(controls.prompt, copied[0]);
  const afterClose = controls.copyInvite();
  pending.get('/api/watch/games/new/invite')({ok:false,status:409});
  await afterClose;
  assert.equal(controls.prompt, '');
  assert.equal(controls.copied, false);
  assert.match(controls.error, /已结束/);
  assert.equal(copied.length, 1);
});
