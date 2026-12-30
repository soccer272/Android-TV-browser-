// Runs in every frame before the page's own scripts. Must never throw into the page.
(() => {
  'use strict';
  // The page can replace any built-in function later on, so the ones that matter are kept from the start.
  const { apply } = Reflect;
  const { stringify } = JSON;
  const method = (owner, name) => { const original = owner[name]; return (self, a, b) => apply(original, self, [a, b]); };
  const getter = (owner, name) => { const { get } = Object.getOwnPropertyDescriptor(owner, name); return (self) => apply(get, self, []); };
  const closest = method(Element.prototype, 'closest');
  const find = method(Element.prototype, 'querySelector');
  const boxOf = method(Element.prototype, 'getBoundingClientRect');
  const at = method(Document.prototype, 'elementFromPoint');
  const allAt = method(Document.prototype, 'elementsFromPoint');
  const hrefOf = getter(HTMLAnchorElement.prototype, 'href');
  const textOf = getter(HTMLElement.prototype, 'innerText');
  const press = HTMLElement.prototype.click;
  const { getComputedStyle } = window;

  const bridge = window.couchGuard;
  const post = bridge && bridge.postMessage;
  try { delete window.couchGuard; } catch (e) {}
  const send = (message) => { try { if (post) apply(post, bridge, [stringify(message)]); } catch (e) {} };
  const isTop = window.top === window;

  const absolute = (url) => { try { return new URL(String(url), document.baseURI).href; } catch (e) { return ''; } };
  const site = (host) => host.split('.').slice(-2).join('.');
  const sameSite = (url) => { try { return site(new URL(url).hostname) === site(location.hostname); } catch (e) { return false; } };

  // ---- Pop-ups ---------------------------------------------------------------------------------------------
  // Pages check whether their pop-up opened, and some refuse to play if it didn't. They get a window that
  // looks open and does nothing.
  const decoyWindow = () => {
    const nothing = () => {};
    const target = {
      closed: false, opener: null, name: '', length: 0, focus: nothing, blur: nothing, close() { target.closed = true; },
      postMessage: nothing, moveTo: nothing, resizeTo: nothing, addEventListener: nothing, removeEventListener: nothing,
      location: { href: 'about:blank', assign: nothing, replace: nothing, reload: nothing, toString: () => 'about:blank' },
      document: { write: nothing, writeln: nothing, open: nothing, close: nothing, body: null, title: '' },
    };
    return target;
  };
  try {
    window.open = new Proxy(window.open, {
      apply(original, self, args) {
        const url = args[0] ? absolute(args[0]) : '';
        // Same-site windows go to the app, which opens them in place.
        if (url && sameSite(url) && navigator.userActivation && navigator.userActivation.isActive) {
          try { Reflect.apply(original, self, [url, '_blank']); } catch (e) {}
        } else {
          send({ type: 'popup', url });
        }
        return decoyWindow();
      },
    });
  } catch (e) {}

  // Scripts also open pop-ups by clicking a link they just made.
  try {
    HTMLAnchorElement.prototype.click = function () {
      const leaves = this.href && /^https?:/.test(this.href) && !sameSite(this.href);
      if (this.href && !/^(https?|blob|data|javascript|about):/.test(this.href)) return;
      if (leaves && (this.target || !this.isConnected)) { send({ type: 'popup', url: this.href }); return; }
      return apply(press, this, []);
    };
  } catch (e) {}

  // ---- Invisible click layers ------------------------------------------------------------------------------
  const holdsVideo = (element) => element.matches('video,audio,canvas,iframe,embed,object') ||
    !!element.querySelector('video,audio,canvas,iframe,embed,object');

  // Players put transparent layers over their own video for controls. Those share a small container with it.
  const belongsToPlayer = (element) => {
    let parent = element.parentElement;
    for (let depth = 0; parent && parent !== document.body && depth < 4; depth++, parent = parent.parentElement) {
      if (parent.querySelector('video')) return true;
    }
    return false;
  };

  // Honest sites put a clear layer behind an open menu, to close it on a click elsewhere. It sits next to that menu.
  const closesMenu = (element) => {
    const parent = element.parentElement;
    return !!parent && parent !== document.body && textOf(parent).trim().length > 0;
  };

  const isTrap = (element) => {
    if (!element || element === document.body || element === document.documentElement) return false;
    if (holdsVideo(element) || (element instanceof HTMLElement ? textOf(element) : '').trim().length > 0) return false;
    const style = apply(getComputedStyle, window, [element]);
    if (style.position !== 'fixed' && style.position !== 'absolute') return false;
    const box = boxOf(element);
    if (box.width * box.height < innerWidth * innerHeight * 0.6) return false;
    const clear = parseFloat(style.opacity) < 0.05 ||
      (style.backgroundImage === 'none' && /^(transparent|rgba\(.*, 0(\.0\d*)?\))$/.test(style.backgroundColor));
    if (!clear || element.querySelector('img,svg,button,input')) return false;
    const link = closest(element, 'a[href]') || find(element, 'a[href]');
    if (link && !sameSite(link.href)) return true;
    if (closesMenu(element)) return false;
    // Inside a player frame the whole view is the player, so only the giveaway top-most layer counts.
    const layer = parseInt(style.zIndex, 10) || 0;
    return isTop ? layer >= 10 && !belongsToPlayer(element) : layer >= 2147483000 && !belongsToPlayer(element);
  };

  const inside = (value, size) => Math.max(0, Math.min(value, size - 1));

  const clearTraps = (x, y) => {
    let removed = 0;
    // A press on the last row can round to just outside the page, where nothing is found.
    const stack = allAt(document, inside(x, innerWidth), inside(y, innerHeight));
    for (let i = 0; i < stack.length && i < 6; i++) {
      const element = stack[i];
      if (!isTrap(element)) continue;
      element.style.setProperty('display', 'none', 'important');
      removed++;
    }
    if (removed) send({ type: 'trap', count: removed });
    return removed;
  };

  // Sign-in and search forms may lead to another site too.
  const reportForm = (start) => {
    const button = start instanceof Element && closest(start, 'button,input[type=submit],input[type=image]');
    if (!button || !(button.form instanceof HTMLFormElement)) return;
    const box = boxOf(button);
    const seen = parseFloat(apply(getComputedStyle, window, [button]).opacity) >= 0.1;
    if (seen && box.width * box.height < innerWidth * innerHeight * 0.35) {
      send({ type: 'form', url: absolute(button.getAttribute('formaction') || button.form.getAttribute('action') || location.href) });
    }
  };

  const visibleLink = (start) => {
    const link = start && closest(start, 'a[href]');
    if (!(link instanceof HTMLAnchorElement)) return null;
    const box = boxOf(link);
    const style = apply(getComputedStyle, window, [link]);
    if (parseFloat(style.opacity) < 0.1 || style.visibility === 'hidden') return null;
    if (box.width * box.height > innerWidth * innerHeight * 0.35) return null;
    const hasContent = textOf(link).trim() || find(link, 'img,svg,picture,video,button') || style.backgroundImage !== 'none';
    return hasContent ? link : null;
  };

  // The browser picks the target of a click when it is pressed. After a layer is cleared that target is gone,
  // so the click is passed on to what was under it. Otherwise people would have to press twice.
  let passOn = null;
  const deliver = () => {
    const target = passOn;
    passOn = null;
    if (target && target.isConnected) apply(press, target, []);
  };
  addEventListener('click', (event) => {
    if (!passOn || !event.isTrusted) return;
    if (passOn.contains(event.target)) { passOn = null; return; }
    event.stopImmediatePropagation();
    event.preventDefault();
    deliver();
  }, true);
  addEventListener('pointerup', () => { if (passOn) setTimeout(deliver, 120); }, true);

  addEventListener('pointerdown', (event) => {
    if (!event.isTrusted) return;
    passOn = null;
    try {
      const cleared = clearTraps(event.clientX, event.clientY);
      const pressed = cleared ? at(document, inside(event.clientX, innerWidth), inside(event.clientY, innerHeight)) : event.target;
      // Never pass a click on to something that sends or changes a form. Nobody saw it when they pressed.
      const inForm = pressed instanceof Element && closest(pressed, 'form,input,select,textarea');
      if (cleared && pressed instanceof HTMLElement && pressed !== document.body && !inForm) passOn = pressed;
      const link = visibleLink(pressed instanceof Element ? pressed : null);
      if (link && isTop) send({ type: 'link', url: hrefOf(link) });
      else if (isTop && !cleared) reportForm(pressed);
    } catch (e) {}
  }, true);
  addEventListener('keydown', (event) => {
    if (!event.isTrusted || event.key !== 'Enter' || !isTop) return;
    const link = document.activeElement && closest(document.activeElement, 'a[href]');
    if (link instanceof HTMLAnchorElement) send({ type: 'link', url: hrefOf(link) });
  }, true);

  // ---- No sound before the first press ---------------------------------------------------------------------
  // The rule desktop Chrome has: silent video may start by itself, sound needs a press on the page first. Frames
  // may start if the page around them allows it.
  try {
    let pressed = false;
    for (const type of ['pointerdown', 'keydown']) {
      addEventListener(type, (event) => { if (event.isTrusted) pressed = true; }, true);
    }
    const media = HTMLMediaElement.prototype;
    const { play, pause } = media;
    const isMuted = getter(media, 'muted');
    const isPaused = getter(media, 'paused');
    const volumeOf = getter(media, 'volume');
    const invited = !isTop && !!document.featurePolicy && document.featurePolicy.allowsFeature('autoplay');
    const tooEarly = (element) => !pressed && !invited && !isMuted(element) && volumeOf(element) > 0 &&
      !(navigator.userActivation && navigator.userActivation.hasBeenActive);
    media.play = new Proxy(play, {
      apply(original, self, args) {
        if (self instanceof HTMLMediaElement && tooEarly(self)) {
          return Promise.reject(new DOMException('play() failed because the user didn\'t interact with the document first.', 'NotAllowedError'));
        }
        return apply(original, self, args);
      },
    });
    // For the autoplay attribute, and for video that starts silent and then turns its sound on.
    const check = (event) => {
      const element = event.target;
      if (element instanceof HTMLMediaElement && !isPaused(element) && tooEarly(element)) apply(pause, element, []);
    };
    addEventListener('play', check, true);
    addEventListener('volumechange', check, true);
  } catch (e) {}

  // ---- Page traps ------------------------------------------------------------------------------------------
  // "Leave this page?" boxes hold people on ad pages.
  try {
    const add = window.addEventListener;
    window.addEventListener = new Proxy(add, {
      apply(original, self, args) { return args[0] === 'beforeunload' ? undefined : Reflect.apply(original, self, args); },
    });
    Object.defineProperty(window, 'onbeforeunload', { get: () => null, set: () => {}, configurable: true });
  } catch (e) {}
  // Ad-block detectors look for these.
  try { if (!('canRunAds' in window)) window.canRunAds = true; } catch (e) {}
  try {
    if (window.Notification) window.Notification.requestPermission = (done) => {
      if (typeof done === 'function') done('denied');
      return Promise.resolve('denied');
    };
  } catch (e) {}

  // ---- Stream finder ---------------------------------------------------------------------------------------
  const inspect = (url, text) => {
    if (typeof text !== 'string') return;
    const head = text.slice(0, 2000).trimStart();
    if (head.startsWith('#EXTM3U')) {
      send({ type: 'manifest', kind: 'HLS', url: absolute(url), master: text.includes('#EXT-X-STREAM-INF'), page: location.href });
    } else if (/<MPD[\s>]/.test(head)) {
      send({ type: 'manifest', kind: 'DASH', url: absolute(url), master: true, page: location.href });
    }
  };
  const couldBeManifest = (type, length) =>
    /mpegurl|dash\+xml/i.test(type) || (/^(text\/|application\/(octet-stream|xml))|^$/i.test(type) && length > 0 && length < 500000);
  try {
    window.fetch = new Proxy(window.fetch, {
      apply(original, self, args) {
        const result = Reflect.apply(original, self, args);
        result.then((response) => {
          const type = response.headers.get('content-type') || '';
          const length = parseInt(response.headers.get('content-length') || '0', 10);
          if (response.ok && couldBeManifest(type, length)) response.clone().text().then((t) => inspect(response.url, t), () => {});
        }).catch(() => {});
        return result;
      },
    });
  } catch (e) {}
  try {
    const sendRequest = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = new Proxy(sendRequest, {
      apply(original, self, args) {
        self.addEventListener('load', () => {
          try { if (self.responseType === '' || self.responseType === 'text') inspect(self.responseURL, self.responseText); } catch (e) {}
        }, { once: true });
        return Reflect.apply(original, self, args);
      },
    });
  } catch (e) {}
})();
