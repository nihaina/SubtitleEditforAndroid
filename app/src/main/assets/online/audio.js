// Injected only for a user-selected mpv route. The native side accepts PCM and fixed status codes.
(() => {
  const key = "__TS_CHANNEL__";
  function connect(event) {
    if (event.data !== key || event.ports.length !== 1) return;
    window.removeEventListener("message", connect);
    const port = event.ports[0];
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
      if (running) port.postMessage(data, [data]);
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

    function update() {
      const active = playing.size > 0;
      if (running === active) return;
      running = active;
      port.postMessage(active ? "playing" : "idle");
      if (active) context.resume().catch(() => port.postMessage("blocked"));
      else context.suspend().catch(() => {});
    }

    async function attach(el) {
      if (!(el instanceof HTMLMediaElement) || el.paused || el.ended) return;
      if (el.mediaKeys) {
        port.postMessage("protected");
        return;
      }
      try {
        if (!context) {
          context = new AudioContext({latencyHint: "interactive"});
          port.postMessage("rate:" + context.sampleRate);
          processing = makeProcessor().then(node => {
            // The processor writes to the port. Its output buffers remain silent.
            node.connect(context.destination);
            return node;
          });
        }
        const node = await processing;
        if (!sources.has(el)) {
          const src = context.createMediaElementSource(el);
          src.connect(node);
          sources.set(el, src);
          for (const ev of ["pause", "ended", "emptied"]) el.addEventListener(ev, () => {
            playing.delete(el);
            update();
          });
        }
        if (!el.paused && !el.ended) playing.add(el);
        update();
      } catch (_) {
        port.postMessage("unsupported");
      }
    }

    // new Audio() players outside the DOM never bubble playback events to document.
    const play = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function(...args) {
      const result = play.apply(this, args);
      if (!this.isConnected) result.then(() => attach(this), () => {});
      return result;
    };
    document.addEventListener("playing", event => attach(event.target), true);
    document.addEventListener("pointerdown", () => {
      if (running && context.state === "suspended") context.resume().catch(() => {});
    }, true);
    document.querySelectorAll("audio, video").forEach(attach);
  }
  window.addEventListener("message", connect);
  return true;
})()
