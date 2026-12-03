const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const {test} = require('node:test');
const vm = require('node:vm');

const protocol = readFileSync(join(__dirname, '../../main/resources/static/protocol.js'), 'utf8');

test('the invitation resolves the handbook on the entry used by the browser', () => {
  for (const [page, guide] of [
    ['http://127.0.0.1:8765/', 'http://127.0.0.1:8765/api/agent/AGENT.md'],
    ['http://[::1]:25123/watch', 'http://[::1]:25123/api/agent/AGENT.md'],
    ['https://sky.example/index.html', 'https://sky.example/api/agent/AGENT.md'],
    ['https://sky.example:9443/astro/watch/?resume=1#sky', 'https://sky.example:9443/astro/api/agent/AGENT.md'],
    ['https://sky.example:9443/astro/observe?from=watch', 'https://sky.example:9443/astro/api/agent/AGENT.md'],
    ['https://sky.example/astro/', 'https://sky.example/astro/api/agent/AGENT.md'],
  ]) {
    const context = vm.createContext({location: new URL(page)});
    vm.runInContext(protocol, context);
    const [, request, header] = context.observationPrompt('test-invite').split('\n');
    assert.equal(request, 'GET ' + guide);
    assert.equal(header, 'Authorization: Bearer test-invite');
  }
});
