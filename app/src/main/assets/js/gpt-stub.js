// Stand-in for Google's page ad libraries, so pages that wait for them carry on.
(() => {
  const chain = new Proxy(function () {}, { get: (t, key) => (key === Symbol.toPrimitive ? () => '' : key === 'then' ? undefined : chain), apply: () => chain });
  const waiting = (window.googletag && window.googletag.cmd) || [];
  const run = (task) => { try { task(); } catch (e) {} return 1; };
  window.googletag = new Proxy({ cmd: { push: run }, apiReady: true, pubadsReady: true }, { get: (t, key) => (key in t ? t[key] : chain) });
  if (Array.isArray(waiting)) waiting.forEach(run);
  window.adsbygoogle = { loaded: true, push() {} };
})();
