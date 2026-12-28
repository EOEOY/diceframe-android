const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { runInNewContext } = require('node:vm');

const script = readFileSync(path.join(__dirname, '../app/src/main/assets/webview-theme.js'), 'utf8');

test('sends the initial page theme and subsequent changes over the host bridge', () => {
  const messages = [];
  const root = {};
  let color = '#070a12';
  let themeChanged;
  let nextFrame;
  let onReady;
  const context = {
    clearRect() {},
    fillRect() {},
    getImageData() {
      const channels = this.fillStyle.slice(1).match(/../g).map((channel) => parseInt(channel, 16));
      return { data: [...channels, 255] };
    },
  };
  const window = {
    __DF_ANDROID__: { postMessage: (message) => messages.push(JSON.parse(message)) },
    addEventListener() {},
  };
  window.top = window;

  runInNewContext(script, {
    window,
    document: {
      readyState: 'loading',
      documentElement: root,
      body: {},
      createElement: () => ({ getContext: () => context }),
      addEventListener(event, callback) {
        assert.equal(event, 'DOMContentLoaded');
        onReady = callback;
      },
    },
    getComputedStyle: () => ({ getPropertyValue: () => color }),
    MutationObserver: class {
      constructor(callback) { themeChanged = callback; }
      observe(target, options) {
        assert.equal(target, root);
        assert.ok(options.attributeFilter.includes('class'));
      }
    },
    requestAnimationFrame: (callback) => { nextFrame = callback; return 1; },
    cancelAnimationFrame() {},
  });

  assert.deepEqual(messages, []);
  onReady();
  for (const next of ['#f4f1ea', '#f4f1ea', '#070a12']) {
    color = next;
    themeChanged();
    nextFrame();
  }
  assert.deepEqual(messages, [
    { method: 'syncSystemBars', params: { bgHex: '#070a12', isLight: false } },
    { method: 'syncSystemBars', params: { bgHex: '#f4f1ea', isLight: true } },
    { method: 'syncSystemBars', params: { bgHex: '#070a12', isLight: false } },
  ]);
});
