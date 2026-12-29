const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { runInNewContext } = require('node:vm');

const script = readFileSync(path.join(__dirname, '../app/src/main/assets/webview-theme.js'), 'utf8');

function createHarness(initialVars, initialLang = '') {
  const messages = [];
  const root = { lang: initialLang };
  let vars = { ...initialVars };
  let themeChanged;
  let nextFrame;
  let onReady;
  const context = {
    clearRect() {},
    fillRect() {},
    getImageData() {
      if (!this.fillStyle || !this.fillStyle.startsWith('#')) {
        return { data: [0, 0, 0, 0] };
      }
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
    getComputedStyle: () => ({
      getPropertyValue: (name) => vars[name] || '',
      backgroundColor: vars['--bg-canvas'] || '',
    }),
    MutationObserver: class {
      constructor(callback) { themeChanged = callback; }
      observe(target, options) {
        assert.equal(target, root);
        assert.ok(options.attributeFilter.includes('class'));
        assert.ok(options.attributeFilter.includes('data-skin'));
      }
    },
    requestAnimationFrame: (callback) => { nextFrame = callback; return 1; },
    cancelAnimationFrame() {},
  });

  return {
    messages,
    ready: () => onReady(),
    setVars: (next) => {
      vars = { ...next };
      themeChanged();
      nextFrame();
    },
    setLang: (nextLang) => {
      root.lang = nextLang;
      themeChanged();
      nextFrame();
    },
  };
}

test('sends initial page theme, skin tokens, and deduplicated changes over the host bridge', () => {
  const darkVars = {
    '--bg-canvas': '#070a12',
    '--bg-surface-1': '#101624',
    '--bg-surface-2': '#182032',
    '--accent-strong': '#34d399',
    '--text-primary': '#e6f4f0',
    '--border-subtle': '#243047',
  };
  const lightVars = {
    '--bg-canvas': '#f4f1ea',
    '--bg-surface-1': '#fff9ee',
    '--bg-surface-2': '#fffcf5',
    '--accent-strong': '#694211',
    '--text-primary': '#282018',
    '--border-subtle': '#ded1bd',
  };
  const h = createHarness(darkVars);

  assert.deepEqual(h.messages, []);
  h.ready();
  h.setVars(lightVars);
  h.setVars(lightVars); // duplicate state should be ignored
  h.setVars(darkVars);

  assert.deepEqual(h.messages, [
    {
      method: 'syncSystemBars',
      params: {
        bgHex: '#070a12',
        isLight: false,
        surfaceHex: '#101624',
        cardHex: '#182032',
        accentHex: '#34d399',
        textHex: '#e6f4f0',
        borderHex: '#243047',
      },
    },
    {
      method: 'syncSystemBars',
      params: {
        bgHex: '#f4f1ea',
        isLight: true,
        surfaceHex: '#fff9ee',
        cardHex: '#fffcf5',
        accentHex: '#694211',
        textHex: '#282018',
        borderHex: '#ded1bd',
      },
    },
    {
      method: 'syncSystemBars',
      params: {
        bgHex: '#070a12',
        isLight: false,
        surfaceHex: '#101624',
        cardHex: '#182032',
        accentHex: '#34d399',
        textHex: '#e6f4f0',
        borderHex: '#243047',
      },
    },
  ]);
});

test('emits empty optional skin tokens when a page only defines --bg-canvas', () => {
  const h = createHarness({ '--bg-canvas': '#120f0c' });
  h.ready();
  assert.deepEqual(h.messages, [
    {
      method: 'syncSystemBars',
      params: {
        bgHex: '#120f0c',
        isLight: false,
        surfaceHex: '',
        cardHex: '',
        accentHex: '',
        textHex: '',
        borderHex: '',
      },
    },
  ]);
});

test('syncs page html lang changes over the bridge for both local and remote pages', () => {
  const h = createHarness({ '--bg-canvas': '#120f0c' }, 'zh-CN');
  h.ready();
  h.setLang('zh-CN'); // duplicate should be ignored
  h.setLang('en');
  h.setLang('ja');

  const localeMessages = h.messages.filter((m) => m.method === 'syncLocale');
  assert.deepEqual(localeMessages, [
    { method: 'syncLocale', params: { locale: 'zh-CN' } },
    { method: 'syncLocale', params: { locale: 'en' } },
    { method: 'syncLocale', params: { locale: 'ja' } },
  ]);
});
