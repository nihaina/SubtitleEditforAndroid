// Installed at document start and reused by audio.js. No URLs leave WebView.
// The function also works at page commit on older WebView versions.
((win, mode) => {
  try {
    // Reading top.location is restricted to same-origin or inherited documents.
    if (win.top.location.protocol !== 'https:') return null;
    if (win.location.origin !== win.top.location.origin && win.location.protocol !== 'about:') return null;
  } catch (_) { return null; }
  const key = Symbol.for('TsumugiSub.media.compat');
  if (win[key]) return win[key];

  const media = win.HTMLMediaElement.prototype;
  const play = media.play;
  const pause = media.pause;
  const set = win.Element.prototype.setAttribute;
  const remove = win.Element.prototype.removeAttribute;
  const states = new WeakMap();
  // Limit learning to this particular player in this document. Pages with
  // multiple players (including ads) must not change one another's requests.
  const approved = new WeakMap();
  const early = new Set();
  const denied = new Set();
  let hooks = false;
  let connected, pendingError;
  const preset = /(^|\.)music\.163\.com$/.test(win.top.location.hostname);
  const fast = mode === 'ANONYMOUS' || (mode === 'AUTO' && preset);

  function address(value) {
    if (!value || typeof value !== 'string') return null;
    try {
      const u = new URL(value, win.document.baseURI);
      return u.protocol === 'https:' && !u.username && !u.password ? u : null;
    } catch (_) { return null; }
  }

  function mediaUrl(el) {
    return address(el.currentSrc || el.getAttribute('src') || el.querySelector('source[src]')?.src);
  }

  function notify(el, event) {
    if (connected) connected.event(el, event);
    else pendingError = [el, event];
  }

  function rememberFailure(url) {
    if (denied.size >= 32) denied.delete(denied.values().next().value);
    denied.add(url);
  }

  // Only undo attributes this script supplied. Do not overwrite a site's
  // crossorigin mode, change DRM, or reload a stream that has been replaced.
  function restore(el, state) {
    if (states.get(el) !== state || !state.owned || el.mediaKeys || el.srcObject ||
        el.getAttribute('crossorigin') !== 'anonymous') return;
    const src = address(el.getAttribute('src')) || mediaUrl(el);
    if (src && src.href !== state.url) return;
    win.clearTimeout(state.timer);
    rememberFailure(state.url);
    approved.delete(el);
    state.owned = false;
    state.restored = true;
    remove.call(el, 'crossorigin');
    notify(el, 'restoring');
    reload(el, state);
  }

  function reload(el, state) {
    const resume = state.resume;
    el.load();
    if (state.time > 0) {
      el.addEventListener('loadedmetadata', () => {
        if (states.get(el) !== state || mediaUrl(el)?.href !== state.url) return;
        if (Number.isFinite(el.duration) && state.time < el.duration) {
          try { el.currentTime = state.time; } catch (_) {}
        }
      }, {once: true});
    }
    if (resume) {
      if (state.rate && state.rate !== 1) el.playbackRate = state.rate;
      play.call(el)?.catch(() => {
        if (states.get(el) === state && !el.error && el.paused) notify(el, 'blocked');
      });
    }
  }

  // An anonymous request can hang without raising a media error. Only bound
  // a playback attempt, never a preload or intentional pause.
  function watchLoad(el, state) {
    if (!state?.owned || state.ready || el.mediaKeys || el.srcObject || !state.resume) return;
    win.clearTimeout(state.timer);
    state.timer = win.setTimeout(() => {
      if (state.resume && !state.ready && !el.paused) restore(el, state);
    }, 8000);
  }

  const observed = new WeakSet();
  function watch(el) {
    if (observed.has(el)) return;
    observed.add(el);
    el.addEventListener('playing', detached);
    el.addEventListener('loadstart', () => watchLoad(el, states.get(el)));
    el.addEventListener('error', event => {
      const state = states.get(el);
      if (!state || el.mediaKeys || state.ready) return;
      if (event.target !== el) {
        if (event.target?.tagName !== 'SOURCE' || address(event.target.src)?.href !== state.url) return;
        // <source> errors need not propagate to the parent media element.
        if (el.querySelectorAll('source[src]').length !== 1) return;
      } else if (!el.error) return;
      if (state.restored) { notify(el, 'cors-error'); return; }
      if (!state.owned || el.getAttribute('crossorigin') !== 'anonymous') return;
      // A failed anonymous request may have depended on ordinary website
      // loading. Restore the original element once and leave output muted.
      restore(el, state);
    }, true);
    el.addEventListener('loadedmetadata', () => {
      const state = states.get(el);
      if (!state || mediaUrl(el)?.href !== state.url) return;
      win.clearTimeout(state.timer);
      state.ready = true;
      if (state.restored) notify(el, 'restored');
    });
  }

  function mark(el, url, resume, retrying = false) {
    if (!(el instanceof win.HTMLMediaElement) || el.mediaKeys || el.srcObject || !url ||
        el.hasAttribute('crossorigin') || denied.has(url.href) || mode === 'ORIGINAL') return null;
    const state = {
      owned: true, restored: false, url: url.href, resume,
      time: retrying ? el.currentTime : 0, rate: el.playbackRate,
      ready: false, timer: 0, retrying
    };
    states.set(el, state);
    watch(el);
    set.call(el, 'crossorigin', 'anonymous');
    return state;
  }

  function prepare(el, value) {
    if (!(el instanceof win.HTMLMediaElement)) return;
    const url = address(value);
    const previous = states.get(el);
    if (previous && previous.url !== url?.href) {
      win.clearTimeout(previous.timer);
      if (previous.owned && el.getAttribute('crossorigin') === 'anonymous') remove.call(el, 'crossorigin');
      states.delete(el);
    }
    if (!url) return;
    const known = preset && /(^|\.)music\.(163\.com|126\.net)$/.test(url.hostname);
    if (mode === 'ANONYMOUS' || (mode === 'AUTO' && (known || approved.get(el) === url.origin)))
      mark(el, url, el.autoplay);
  }

  function hookSources() {
    if (hooks) return;
    hooks = true;
    function hook(prototype, owner) {
      const src = Object.getOwnPropertyDescriptor(prototype, 'src');
      if (src?.configurable && src.set) {
        Object.defineProperty(prototype, 'src', {...src, set(value) {
          prepare(owner(this), value);
          src.set.call(this, value);
        }});
      }
      const write = prototype.setAttribute;
      prototype.setAttribute = function(name, value) {
        if (typeof name === 'string' && name.toLowerCase() === 'src') prepare(owner(this), value);
        return write.call(this, name, value);
      };
    }
    hook(media, el => el);
    hook(win.HTMLSourceElement.prototype, el => el.parentElement);
    // A failed request must never restart a player paused by the user or the
    // native player. load()'s own asynchronous pause event isn't a user pause.
    media.pause = function(...args) {
      const state = states.get(this);
      if (state) {
        state.resume = false;
        win.clearTimeout(state.timer);
      }
      return pause.apply(this, args);
    };
  }
  if (fast) {
    hookSources();
    win.Audio = new Proxy(win.Audio, {
      construct(target, args, newTarget) {
        if (typeof args[0] !== 'string') return Reflect.construct(target, args, newTarget);
        const audio = Reflect.construct(target, [], newTarget);
        audio.src = args[0];
        return audio;
      }
    });
    const selector = 'audio[src],video[src],source[src]';
    function markup(el) {
      const player = el.tagName === 'SOURCE' ? el.parentElement : el;
      if (player?.hasAttribute('src') && el !== player) return;
      if (player && !player.currentSrc) prepare(player, el.getAttribute('src'));
    }
    new win.MutationObserver(changes => {
      for (const change of changes) for (const node of change.addedNodes) {
        if (node.nodeType !== 1) continue;
        if (node.matches(selector)) markup(node);
        if (node.childElementCount) node.querySelectorAll(selector).forEach(markup);
      }
    }).observe(win.document, {childList:true, subtree:true});
  }

  function crossOrigin(el) {
    const url = mediaUrl(el);
    if (!url || el.mediaKeys || el.srcObject || el.hasAttribute('crossorigin') ||
        url.origin === win.top.location.origin) return null;
    return url;
  }

  // Reattempt only a currently playing, unmodified HTTPS media element.
  // Merely being silent or loading a page is never enough.
  function retry(el, expected) {
    const url = crossOrigin(el);
    if (!url || expected !== url.href || mode === 'ORIGINAL' || denied.has(url.href) ||
        el.paused || el.ended || el.muted || el.volume === 0 || el.seeking) return false;
    const state = mark(el, url, true, true);
    if (!state) return false;
    hookSources();
    notify(el, 'retrying');
    reload(el, state);
    return true;
  }

  const api = {
    connect(callbacks) {
      connected = callbacks;
      for (const el of early) if (!el.paused) callbacks.playing(el);
      early.clear();
      if (pendingError) callbacks.event(...pendingError);
      pendingError = null;
    },
    check(el) {
      const url = mediaUrl(el);
      const state = states.get(el);
      if (state && state.url === url?.href) {
        if (state.restored) return {event: 'restored'};
        if (state.owned && el.crossOrigin === 'anonymous')
          return {event: 'anonymous', verify: state.retrying ? url.href : null};
      }
      if (!crossOrigin(el)) return null;
      if (denied.has(url.href)) return {event: 'restored'};
      if (mode === 'ORIGINAL') return {event: 'cors'};
      return {event: 'checking', url: url.href};
    },
    confirm(el, expected) {
      const state = states.get(el);
      if (!state?.owned || !state.retrying || state.url !== expected || el.currentSrc !== expected ||
          el.crossOrigin !== 'anonymous' || el.mediaKeys || el.srcObject || el.error) return;
      const url = address(expected);
      if (url) approved.set(el, url.origin);
      state.retrying = false;
    },
    retry,
  };
  // A detached new Audio() never bubbles its playing event to document.
  media.play = function(...args) {
    const state = states.get(this);
    if (state) {
      state.resume = true;
      watchLoad(this, state);
    }
    const result = play.apply(this, args);
    if (!this.isConnected) {
      if (!connected && early.size < 16) early.add(this);
      if (!observed.has(this)) watch(this);
    }
    return result;
  };
  function detached() { if (!this.isConnected) connected?.playing(this); }
  Object.defineProperty(win, key, {value: api, configurable: true});
  return api;
})
