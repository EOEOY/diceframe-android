(function () {
  const bridge = window.__DF_ANDROID__;
  if (window.top !== window || typeof bridge?.postMessage !== 'function') return;

  function observeTheme() {
    const root = document.documentElement;
    if (!document.body) return;

    // Normalize CSS colors (including wide-gamut & translucent skin tokens) to opaque sRGB.
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 1;
    const context = canvas.getContext('2d', { willReadFrequently: true });
    if (!context) return;

    let frame = 0;
    let lastSignature = '';
    let lastLocale = '';

    function readPageLocale() {
      const rawLang =
        (typeof root.lang === 'string' && root.lang) ||
        (typeof root.getAttribute === 'function' ? root.getAttribute('lang') : '') ||
        '';
      const attrLang = String(rawLang).trim();
      if (attrLang) return attrLang;
      try {
        if (typeof localStorage !== 'undefined' && localStorage) {
          return (
            localStorage.getItem('diceframe_locale') ||
            localStorage.getItem('trpg_locale') ||
            ''
          ).trim();
        }
      } catch (_) {
        // Ignore storage errors in restricted origins
      }
      return '';
    }

    function syncLocale() {
      const locale = readPageLocale();
      if (!locale || locale === lastLocale) return;
      lastLocale = locale;
      bridge.postMessage(JSON.stringify({ method: 'syncLocale', params: { locale } }));
    }

    function toRgbHex(cssColor, backdropHex) {
      if (!cssColor) return null;
      context.clearRect(0, 0, 1, 1);
      // Probe raw alpha first so transparent/unset tokens are rejected instead of falling back to backdrop.
      context.fillStyle = 'rgba(0, 0, 0, 0)';
      context.fillStyle = cssColor;
      context.fillRect(0, 0, 1, 1);
      const probe = context.getImageData(0, 0, 1, 1).data;
      if (!probe[3]) return null;

      if (backdropHex && probe[3] < 255) {
        context.clearRect(0, 0, 1, 1);
        context.fillStyle = backdropHex;
        context.fillRect(0, 0, 1, 1);
        context.fillStyle = cssColor;
        context.fillRect(0, 0, 1, 1);
      }
      const [red, green, blue] = context.getImageData(0, 0, 1, 1).data;
      return {
        hex: '#' + [red, green, blue].map((v) => v.toString(16).padStart(2, '0')).join(''),
        red,
        green,
        blue,
      };
    }

    function readTokenHex(styles, names, backdropHex) {
      for (let i = 0; i < names.length; i += 1) {
        const raw = styles.getPropertyValue(names[i]).trim();
        const parsed = toRgbHex(raw, backdropHex);
        if (parsed) return parsed.hex;
      }
      return '';
    }

    function sync() {
      syncLocale();
      const styles = getComputedStyle(root);
      const canvasColor = styles.getPropertyValue('--bg-canvas').trim();
      const bg = toRgbHex(canvasColor, null) || toRgbHex(getComputedStyle(document.body).backgroundColor, null);
      if (!bg) return;

      const isLight = (0.299 * bg.red + 0.587 * bg.green + 0.114 * bg.blue) / 255 > 0.55;
      const surfaceHex = readTokenHex(styles, ['--bg-surface-1', '--bg-elevated'], bg.hex);
      const cardBackdrop = surfaceHex || bg.hex;
      const cardHex = readTokenHex(styles, ['--bg-surface-2', '--bg-surface-1'], cardBackdrop);
      const accentHex = readTokenHex(styles, ['--accent-strong', '--accent'], cardBackdrop);
      const textHex = readTokenHex(styles, ['--text-primary'], cardBackdrop);
      const borderHex = readTokenHex(styles, ['--border-subtle', '--border-default'], cardBackdrop);

      const signature = [bg.hex, isLight ? '1' : '0', surfaceHex, cardHex, accentHex, textHex, borderHex].join('|');
      if (signature === lastSignature) return;

      bridge.postMessage(
        JSON.stringify({
          method: 'syncSystemBars',
          params: {
            bgHex: bg.hex,
            isLight,
            surfaceHex,
            cardHex,
            accentHex,
            textHex,
            borderHex,
          },
        }),
      );
      lastSignature = signature;
    }

    function schedule() {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(sync);
    }

    new MutationObserver(schedule).observe(root, {
      attributes: true,
      attributeFilter: ['class', 'data-theme', 'data-skin', 'style', 'lang'],
    });
    window.addEventListener('load', schedule, { once: true });
    sync();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', observeTheme, { once: true });
  } else {
    observeTheme();
  }
})();
