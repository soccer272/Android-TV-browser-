// Stand-in for Google's video ad library. Players wait for it, so it answers "no ads" and the video starts.
(() => {
  if (window.google && window.google.ima) return;
  class Emitter {
    constructor() { this.handlers = {}; }
    addEventListener(types, handler) { for (const t of [].concat(types)) (this.handlers[t] ||= []).push(handler); }
    removeEventListener(type, handler) { this.handlers[type] = (this.handlers[type] || []).filter((h) => h !== handler); }
    emit(type, event) { for (const handler of this.handlers[type] || []) { try { handler(event); } catch (e) {} } }
    destroy() { this.handlers = {}; }
  }
  const settings = new Proxy(function () {}, { get: (t, key) => (key === 'prototype' ? t.prototype : () => ''), });
  const AdErrorEvent = { Type: { AD_ERROR: 'adError' } };
  const noAds = {
    getError: () => ({ getErrorCode: () => 1009, getVastErrorCode: () => 303, getMessage: () => 'No ads', getType: () => 'adLoadError', getInnerError: () => null, toString: () => 'No ads' }),
    getUserRequestContext: () => ({}), type: 'adError',
  };
  class AdsLoader extends Emitter {
    getSettings() { return settings; }
    contentComplete() {}
    requestAds() { setTimeout(() => this.emit(AdErrorEvent.Type.AD_ERROR, noAds), 0); }
  }
  class AdDisplayContainer { initialize() {} destroy() {} }
  class AdsRequest { setAdWillAutoPlay() {} setAdWillPlayMuted() {} setContinuousPlayback() {} }
  class AdsRenderingSettings {}
  const names = (...list) => Object.fromEntries(list.map((n) => [n, n.toLowerCase()]));
  window.google = window.google || {};
  window.google.ima = {
    AdsLoader, AdDisplayContainer, AdsRequest, AdsRenderingSettings, AdErrorEvent, settings,
    AdsManagerLoadedEvent: { Type: { ADS_MANAGER_LOADED: 'adsManagerLoaded' } },
    AdEvent: { Type: names('AD_BREAK_READY', 'ALL_ADS_COMPLETED', 'CLICK', 'COMPLETE', 'CONTENT_PAUSE_REQUESTED', 'CONTENT_RESUME_REQUESTED', 'FIRST_QUARTILE', 'IMPRESSION', 'LOADED', 'LOG', 'MIDPOINT', 'PAUSED', 'RESUMED', 'SKIPPED', 'STARTED', 'THIRD_QUARTILE', 'USER_CLOSE') },
    AdError: { ErrorCode: {}, Type: {} }, ViewMode: { NORMAL: 'normal', FULLSCREEN: 'fullscreen' },
    ImaSdkSettings: { VpaidMode: { DISABLED: 0, ENABLED: 1, INSECURE: 2 }, CompanionBackfillMode: {} },
    UiElements: {}, OmidAccessMode: {}, VERSION: '3.0.0',
  };
})();
