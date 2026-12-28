(function () {
  const bridge = window.__DF_ANDROID__;
  if (window.top !== window || typeof bridge?.postMessage !== 'function') return;

  function observeTheme() {
    const root = document.documentElement;
    if (!document.body) return;

    // Normalize CSS colors (including wide-gamut skin tokens) to sRGB for Android.
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 1;
    const context = canvas.getContext('2d', { willReadFrequently: true });
    if (!context) return;

    let frame = 0;
    let lastColor;

    function sync() {
      const canvasColor = getComputedStyle(root).getPropertyValue('--bg-canvas').trim();
      context.clearRect(0, 0, 1, 1);
      context.fillStyle = 'transparent';
      context.fillStyle = canvasColor || getComputedStyle(document.body).backgroundColor;
      context.fillRect(0, 0, 1, 1);
      const [red, green, blue, alpha] = context.getImageData(0, 0, 1, 1).data;
      if (!alpha) return;
      const bgHex = '#' + [red, green, blue].map((value) => value.toString(16).padStart(2, '0')).join('');
      if (bgHex === lastColor) return;

      const isLight = (0.299 * red + 0.587 * green + 0.114 * blue) / 255 > 0.55;
      bridge.postMessage(JSON.stringify({ method: 'syncSystemBars', params: { bgHex, isLight } }));
      lastColor = bgHex;
    }

    function schedule() {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(sync);
    }

    new MutationObserver(schedule).observe(root, {
      attributes: true,
      attributeFilter: ['class', 'data-theme', 'data-skin', 'style'],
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
