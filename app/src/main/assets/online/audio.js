// Playback controls are available on all routes. PCM and compatibility logic
// are enabled only for a user-selected mpv or USB output.
(() => {
  const key = "__TS_CHANNEL__";
  function connect(event) {
    if (event.data !== key || event.ports.length !== 1) return;
    window.removeEventListener("message", connect);
    const port = event.ports[0];
    const capture = __TS_CAPTURE__;
    const install = __TS_COMPAT_INSTALL__;
    const policies = new WeakMap();
    let candidate = null;
    const sources = new WeakMap();
    const playing = new Set();
    let context, processing, running = false;

    // Same packet layout for AudioWorklet and the compatibility path on pages blocking blob modules.
    function createPacker(send) {
      const samples = __TS_FRAMES__ * 2;
      let packet = new Float32Array(samples), pos = 0;
      return (left, right = left) => {
        if (!left) return;
        for (let i = 0; i < left.length; ++i) {
          packet[pos++] = Math.max(-1, Math.min(1, left[i]));
          packet[pos++] = Math.max(-1, Math.min(1, right[i]));
          if (pos === packet.length) {
            send(packet.buffer);
            packet = new Float32Array(samples);
            pos = 0;
          }
        }
      };
    }

    function forward(data) {
      if (!running) return;
      if (candidate) checkSilence(data);
      if (running) port.postMessage(data, [data]);
    }

    // Only scan a short window for a known cross-origin source. Stop once a
    // real sample arrives. No retries for muted, mixed, paused or replaced media.
    function checkSilence(data) {
      const {el, url, policy, verifying} = candidate;
      if (current !== el || playing.size !== 1 || el.paused || el.ended ||
          el.currentSrc !== url || el.mediaKeys || el.srcObject ||
          (!verifying && el.hasAttribute('crossorigin'))) {
        candidate = null;
        return;
      }
      if (el.muted || el.volume === 0 || el.seeking || el.readyState < 2 || el.playbackRate === 0) {
        candidate.frames = 0;
        candidate.start = el.currentTime;
        return;
      }
      const samples = new Float32Array(data);
      for (let i = 0; i < samples.length; ++i) {
        if (Math.abs(samples[i]) > 0.00001) {
          if (verifying) policy.confirm(el, url);
          candidate = null;
          return;
        }
      }
      candidate.frames += samples.length / 2;
      if (verifying) {
        if (candidate.frames >= context.sampleRate * 3) candidate = null;
      } else if (candidate.frames >= context.sampleRate * .65 && el.currentTime > candidate.start) {
        candidate = null;
        if (!policy.retry(el, url)) send('cors');
      }
    }

    async function makeProcessor() {
      if (context.audioWorklet) {
        const code = createPacker.toString() + `
          class WebPcm extends AudioWorkletProcessor {
            constructor() {
              super();
              this.pack = createPacker(data => this.port.postMessage(data, [data]));
            }
            process(inputs) {
              this.pack(inputs[0][0], inputs[0][1]);
              return true;
            }
          }
          registerProcessor("web-pcm", WebPcm);
        `;
        const url = URL.createObjectURL(new Blob([code], {type: "text/javascript"}));
        try {
          await context.audioWorklet.addModule(url);
          const node = new AudioWorkletNode(context, "web-pcm", {
            channelCount: 2, channelCountMode: "explicit", outputChannelCount: [2]
          });
          node.port.onmessage = event => forward(event.data);
          return node;
        } catch (_) {
          // CSP may disallow loading a blob module.
        } finally {
          URL.revokeObjectURL(url);
        }
      }
      const node = context.createScriptProcessor(512, 2, 2);
      const pack = createPacker(forward);
      node.onaudioprocess = event => pack(event.inputBuffer.getChannelData(0), event.inputBuffer.getChannelData(1));
      return node;
    }

    const seen = new WeakSet();
    const documents = new WeakSet();
    let current = null, preview = null, frozen = false, lastUpdate = 0, serial = 0;
    const isMedia = el => {
      try { return el instanceof el.ownerDocument.defaultView.HTMLMediaElement; }
      catch (_) { return false; }
    };
    const send = text => port.postMessage(text);
    function status(force = false) {
      const el = current;
      if (!el || !force && performance.now() - lastUpdate < 350) return;
      lastUpdate = performance.now();
      const meta = el.ownerDocument.defaultView?.navigator.mediaSession?.metadata || navigator.mediaSession?.metadata;
      const playing = !el.paused && !el.ended && !frozen;
      send('media:' + JSON.stringify({
        id: serial, title: (meta?.title || el.title || document.title || '').slice(0, 180),
        artist: (meta?.artist || '').slice(0, 120),
        playing, ended: el.ended, video: el.tagName === 'VIDEO' && el.videoWidth > 0,
        pos: Math.round(el.currentTime * 1000) || 0,
        duration: Number.isFinite(el.duration) ? Math.round(el.duration * 1000) : 0,
        speed: el.playbackRate
      }));
    }

    function update() {
      const active = playing.size > 0 && !frozen;
      if (running === active) return;
      running = active;
      if (!capture || !context) return;
      send(active ? 'playing' : 'idle');
      if (active) context.resume().catch(() => send('blocked'));
      else context.suspend().catch(() => {});
    }

    // Keep the site's element and clock when showing the video in the player.
    function stage(enabled) {
      if (preview) {
        const {nodes, css} = preview;
        for (let i = 0; i < nodes.length; i++) {
          for (const [key, value, priority] of css[i]) {
            if (value) nodes[i].style.setProperty(key, value, priority);
            else nodes[i].style.removeProperty(key);
          }
        }
        preview = null;
      }
      if (!enabled || current?.tagName !== 'VIDEO' || !current.isConnected) return;
      const nodes = [], css = [];
      function style(node, values) {
        nodes.push(node);
        css.push(Object.keys(values).map(k => [k, node.style.getPropertyValue(k), node.style.getPropertyPriority(k)]));
        for (const k in values) node.style.setProperty(k, values[k], 'important');
      }
      let node = current;
      while (node) {
        for (let p = node.parentElement; p; p = p.parentElement) {
          style(p, {transform:'none', filter:'none', perspective:'none', contain:'none',
                    'clip-path':'none', 'z-index':'2147483647', overflow:'visible'});
        }
        style(node, {position:'fixed', inset:'0', height:'100vh', width:'100vw',
                     'max-height':'none', 'max-width':'none', 'object-fit':'contain',
                     'z-index':'2147483647', transform:'none', margin:'0', background:'black'});
        node = node.ownerDocument.defaultView.frameElement;
      }
      preview = {nodes, css};
      send('staged');
    }

    port.onmessage = event => {
      const command = event.data;
      if (command === 'resume') { frozen = false; return; }
      if (command === 'freeze' || command === 'pause') {
        candidate = null;
        if (command === 'freeze') frozen = true;
        for (const el of playing) el.pause();
        current?.pause();
        update();
        status(true);
        return;
      }
      if (!current || frozen) return;
      if (command === 'play') {
        current.play().catch(() => send('blocked'));
      } else if (command.startsWith('seek:') && Number.isFinite(current.duration)) {
        const seconds = Number(command.slice(5)) / 1000;
        if (Number.isFinite(seconds)) current.currentTime = Math.max(0, Math.min(seconds, current.duration));
      } else if (command.startsWith('speed:')) {
        const rate = Number(command.slice(6));
        if (rate >= 0.25 && rate <= 4) current.playbackRate = rate;
      } else if (command === 'stage' || command === 'page') {
        stage(command === 'stage');
      }
    };
    port.start();

    function track(el) {
      if (seen.has(el)) return;
      seen.add(el);
      el.addEventListener('timeupdate', () => { if (el === current) status(); });
      for (const ev of ['loadedmetadata', 'durationchange', 'resize', 'seeked', 'ratechange']) {
        el.addEventListener(ev, () => { if (el === current) status(true); });
      }
      for (const ev of ['pause', 'ended', 'emptied', 'error']) el.addEventListener(ev, () => {
        if (candidate?.el === el) candidate = null;
        playing.delete(el);
        if (el === current && playing.size) { current = [...playing].pop(); ++serial; }
        update();
        status(true);
      });
    }

    async function attach(el) {
      if (!isMedia(el) || el.paused || el.ended) return;
      if (frozen) { el.pause(); return; }
      if (el.mediaKeys && capture) { send('protected'); return; }
      track(el);
      if (el !== current) {
        if (preview) stage(false);
        current = el;
        ++serial;
      }
      status(true);
      if (!capture) { playing.add(el); update(); return; }
      try {
        if (!context) {
          context = new AudioContext({latencyHint: 'interactive'});
          processing = makeProcessor().then(node => {
            node.connect(context.destination);
            return node;
          });
        }
        send('rate:' + context.sampleRate);
        const node = await processing;
        if (frozen || el.paused || el.ended) return;
        if (!sources.has(el)) {
          const src = context.createMediaElementSource(el);
          src.connect(node);
          sources.set(el, src);
        }
        playing.add(el);
        update();
        const policy = policies.get(el.ownerDocument);
        const check = policy?.check(el);
        const url = check?.url || check?.verify;
        candidate = url && playing.size === 1 ?
          {el, policy, url, verifying: !!check.verify, frames: 0, start: el.currentTime} : null;
        if (check) send(check.event);
      } catch (_) {
        send('unsupported');
      }
    }

    function observe(doc) {
      if (!doc || documents.has(doc)) return;
      const win = doc.defaultView;
      // Access to contentDocument was already checked by the browser, including
      // about:blank / srcdoc players which inherit their parent's origin.
      if (!win) return;
      documents.add(doc);
      doc.addEventListener('playing', e => attach(e.target), true);
      const policy = capture && install(win, '__TS_COMPAT_MODE__');
      if (policy) {
        policies.set(doc, policy);
        policy.connect({
          playing: attach,
          event(el, code) {
            if (!frozen && (!current || el === current || current.paused)) send(code);
          }
        });
      } else {
        const media = win.HTMLMediaElement.prototype;
        const play = media.play;
        media.play = function(...args) {
          const result = play.apply(this, args);
          if (!this.isConnected) result?.then(() => attach(this), () => {});
          return result;
        };
      }
      doc.addEventListener('pointerdown', () => {
        if (running && context?.state === 'suspended') context.resume().catch(() => {});
      }, true);
      const frame = item => {
        try { observe(item.contentDocument); } catch (_) { /* only same-origin frames */ }
      };
      doc.addEventListener('load', e => { if (e.target?.tagName === 'IFRAME') frame(e.target); }, true);
      doc.querySelectorAll('iframe').forEach(frame);
      doc.querySelectorAll('audio, video').forEach(attach);
    }
    observe(document);
  }
  window.addEventListener("message", connect);
  return true;
})()
