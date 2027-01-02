// sysmic.js - vrfrida's system-wide soundboard (root). Injected into audioserver by the vrfrida app.
// Every app that records the mic (Meta party chat, every game's voice chat, recorders) reads it through
// audioflinger's RecordThread, which pulls each block from the HAL (StreamInHalHidl::read).
// This works on that block before audioflinger hands it to the apps, so they all get it as your voice:
//   soundboard    adds a sound
//   voice changer pitch / formant shift (TD-PSOLA) + effects, gain, noise gate
//   feedback      copies the result into a ring that a C hook on the speaker output mixes in: StreamOutHal*::write, and
//                 AudioStreamInternalPlay::write for AAudio's shared mixer (newer Quest OS plays everything through that)
// Per-app volume: a C hook on AudioMixer::setParameter scales the volume the mixer gets for chosen tracks (the app
// maps package -> mixer track names from dumpsys). Both C hooks run on audio threads (FastMixer is real-time), so
// they never touch JS: JS only fills their tables / ring.
//
// Commands come one per line on frida-inject's stdin (-i), into rpc.exports.onFridaStdin:
//   {"cmd":"fmt","sizes":{"7680":[8,3,48000]},"outs":{"1536":[8,3,48000]}}  HAL buffer bytes -> [frame size, audio_format_t, rate]
//   {"cmd":"load","rate":24000}            start a new sound (16-bit mono PCM follows)
//   {"cmd":"chunk","b64":"..."}            more of its samples, base64 little-endian int16
//   {"cmd":"play"} / {"cmd":"stop"}
//   {"cmd":"set","vol":1,"mute":false,"loop":false}
//   {"cmd":"vc","on":true,"pitch":0,"formant":1,...}   voice changer + mic settings (see VC)
//   {"cmd":"mon","on":true,"vol":0.7,"sounds":false}   feedback
//   {"cmd":"appvol","list":[[tid,name,vol],...]}       per-app volume (tid 0 = normal mixer track id)
//   {"cmd":"status"}
// Status lines are printed as "[sysmic] ..." (frida-inject writes them to the log the app reads).

var S = { vol: 1, mute: false, loop: false,
          load: null, loadRate: 24000, loadLen: 0, pcm: null, srcRate: 24000,
          streams: {},   // per input stream: { cur, done, at, fmt, v }. Each recording app (party chat + a game) gets its own
                         // cursor: one shared cursor played the sound at 2x when two apps recorded at once
          reads: 0, mixed: 0, lastRead: 0, err: "", owner: "", ownerAt: 0, xb: new Float32Array(4096) };
var VC = { on: false, pitch: 0, formant: 1, shake: 0, mono: false, monoHz: 120, radio: 0, drive: 0, crush: 0, ring: 0,
           whisper: 0, echo: 0, reverb: 0, gain: 1, gate: 0, muteMic: false };
var MONC = { on: false, vol: 0.7, sounds: false };

function say(m) { console.log("[sysmic] " + m); }

var B64 = new Int16Array(128);
(function () { var a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"; for (var i = 0; i < 128; i++) B64[i] = -1; for (var j = 0; j < 64; j++) B64[a.charCodeAt(j)] = j; })();
function b64bytes(s) {
    s = s.replace(/[^A-Za-z0-9+/]/g, "");
    var n = Math.floor(s.length * 3 / 4), out = new Uint8Array(n), o = 0, i = 0;
    for (; i + 3 < s.length; i += 4) {
        var v = (B64[s.charCodeAt(i)] << 18) | (B64[s.charCodeAt(i + 1)] << 12) | (B64[s.charCodeAt(i + 2)] << 6) | B64[s.charCodeAt(i + 3)];
        out[o++] = v >> 16 & 255; out[o++] = v >> 8 & 255; out[o++] = v & 255;
    }
    var rest = s.length - i;
    if (rest >= 2) {
        var w = (B64[s.charCodeAt(i)] << 18) | (B64[s.charCodeAt(i + 1)] << 12) | (rest > 2 ? B64[s.charCodeAt(i + 2)] << 6 : 0);
        out[o++] = w >> 16 & 255; if (rest > 2) out[o++] = w >> 8 & 255;
    }
    return out.subarray(0, o);
}

function chunk(b64) {
    if (!S.load) return;
    var b = b64bytes(b64), n = b.length >> 1;
    if (S.loadLen + n > S.load.length) {           // grow
        var bigger = new Float32Array(Math.max(S.load.length * 2, S.loadLen + n));
        bigger.set(S.load.subarray(0, S.loadLen)); S.load = bigger;
    }
    var dv = new DataView(b.buffer, b.byteOffset, n * 2);
    for (var i = 0; i < n; i++) S.load[S.loadLen + i] = dv.getInt16(i * 2, true) / 32768;
    S.loadLen += n;
}

// ---- voice changer: TD-PSOLA pitch + formant shift ----
// Pitch is found with YIN, grains one pitch period long are cut at each period and laid down again at the new
// spacing, so the pitch moves but the formants (the "size" of the throat) stay. Formants move separately by
// resampling inside each grain. Moving both the right amount is what sounds like another person, not a chipmunk.
function Voice(rate) {
    var N = 16384;
    this.rate = rate; this.N = N; this.mask = N - 1;
    this.inb = new Float32Array(N); this.outb = new Float32Array(N); this.ws = new Float32Array(N);
    this.n = 0; this.D = 0; this.syn = 0; this.det = 0; this.last = 0; this.vib = 0;
    this.Tmin = Math.floor(rate / 420); this.Tmax = Math.ceil(rate / 75); this.Tu = Math.round(rate * 0.008);
    this.T = rate / 140; this.voiced = false;
    this.mk = new Float64Array(128); this.mT = new Float32Array(128); this.mV = new Uint8Array(128); this.mc = 0;
    this.dec = Math.max(1, Math.round(rate / 12000));
    this.W = 256; this.tmax = Math.ceil(this.Tmax / this.dec) + 2; this.tmin = Math.max(2, Math.floor(this.Tmin / this.dec));
    this.dbuf = new Float32Array(this.W + this.tmax + 2); this.dd = new Float32Array(this.tmax + 2);
    this.echo = new Float32Array(Math.ceil(rate * 0.6)); this.ei = 0;
    var ms = function (x) { return Math.round(x * rate / 1000); };
    this.combs = [29.7, 37.1, 41.1, 43.7].map(function (d) { return { b: new Float32Array(ms(d)), i: 0, lp: 0 }; });
    this.aps = [5.0, 1.7].map(function (d) { return { b: new Float32Array(ms(d)), i: 0 }; });
    this.hp = bq("hp", 450, 0.7, rate); this.lp = bq("lp", 3000, 0.7, rate);
    this.ringPh = 0; this.hold = 0; this.holdN = 0; this.env = 0; this.gg = 1;
}
// YIN on a decimated copy of the newest audio: sets T (period, samples) and voiced
Voice.prototype.detect = function () {
    var dec = this.dec, W = this.W, tmax = this.tmax, len = W + tmax, start = this.n - len * dec;
    if (start < 0) return;
    var d = this.dbuf, inb = this.inb, m = this.mask, e = 0, i, k;
    for (i = 0; i < len; i++) { var acc = 0, base = start + i * dec; for (k = 0; k < dec; k++) acc += inb[(base + k) & m]; d[i] = acc / dec; }
    for (i = 0; i < W; i++) e += d[i] * d[i];
    if (Math.sqrt(e / W) < 0.004) { this.voiced = false; return; }
    var dd = this.dd, run = 0, best = -1;
    dd[0] = 1;
    for (var tau = 1; tau <= tmax; tau++) {
        var s = 0;
        for (i = 0; i < W; i++) { var df = d[i] - d[i + tau]; s += df * df; }
        run += s;
        dd[tau] = run > 0 ? s * tau / run : 1;
    }
    for (tau = this.tmin; tau < tmax; tau++) {
        if (dd[tau] < 0.15) { while (tau + 1 < tmax && dd[tau + 1] < dd[tau]) tau++; best = tau; break; }
    }
    if (best < 0) { this.voiced = false; return; }
    var a = dd[best - 1], b = dd[best], c = dd[best + 1], den = a - 2 * b + c;
    var t = (best + (den > 0 ? 0.5 * (a - c) / den : 0)) * dec;
    if (t < this.Tmin || t > this.Tmax) { this.voiced = false; return; }
    this.T = this.voiced && Math.abs(t - this.T) < this.T * 0.2 ? this.T * 0.8 + t * 0.2 : t;
    this.voiced = true;
};
// x: mono block, changed in place (it comes out D samples later). pr: { p: pitch ratio, f: formant ratio, mono, monoHz, shake }
Voice.prototype.run = function (x, F, pr) {
    var m = this.mask, inb = this.inb, outb = this.outb, ws = this.ws, rate = this.rate, i;
    var n0 = this.n;
    for (i = 0; i < F; i++) inb[(n0 + i) & m] = x[i];
    var n = this.n = n0 + F;
    if (n - this.det >= 384) { this.det = n; this.detect(); }
    // latency: a grain at s reads input up to s + L + T/2 and writes output up to s + L/f
    var pmin = pr.p * Math.pow(2, -pr.shake / 1200);
    var Lmax = Math.max(this.Tmax / Math.min(1, pmin), pr.mono ? rate / pr.monoHz : 0, this.Tu);
    var D = Math.min((this.N >> 1) - 1, Math.ceil(Lmax + Lmax / pr.f + this.Tmax / 2) + 16);
    if (D !== this.D) { if (this.D) { outb.fill(0); ws.fill(0); } this.D = D; this.syn = n0 - D; }
    if (this.syn < n0 - D) this.syn = n0 - D;
    // analysis marks, one per period, moved onto the waveform's peak so grains line up
    var Tm = this.voiced ? this.T : this.Tu;
    while (this.last + Tm * 1.25 < n) {
        var c = Math.round(this.last + Tm), best = c;
        if (this.voiced) {
            var r = Math.floor(Tm / 4), bv = -1e9;
            for (var q = c - r; q <= c + r; q++) { var v = inb[q & m]; if (v > bv) { bv = v; best = q; } }
            if (best - this.last < this.Tmin) best = c;
        }
        var j = this.mc & 127;
        this.mk[j] = best; this.mT[j] = Tm; this.mV[j] = this.voiced ? 1 : 0; this.mc++;
        this.last = best;
    }
    // synthesis: one grain per output period
    var limit = n - Lmax - (this.Tmax >> 1) - 1, f = pr.f;
    while (this.syn <= limit) {
        var s = Math.round(this.syn), bj = -1, bd = 1e18;
        for (var h = this.mc - 1; h >= 0 && h >= this.mc - 128; h--) {
            var mk = this.mk[h & 127], dist = Math.abs(mk - s);
            if (dist < bd) { bd = dist; bj = h & 127; }
            if (mk < s - 2 * this.Tmax) break;
        }
        if (bj < 0) { this.syn += this.Tu; continue; }
        var M0 = this.mk[bj], T = this.mT[bj], hop;
        if (!this.mV[bj]) { hop = T; M0 = s; }   // unvoiced (s, f, breath): plain overlap-add in place, no pitch to move
        else if (pr.mono) hop = rate / pr.monoHz;
        else {
            var pp = pr.p;
            if (pr.shake) { pp *= Math.pow(2, pr.shake * Math.sin(this.vib) / 1200); this.vib += 2 * Math.PI * 5.5 * T / pp / rate; }
            hop = T / pp;
        }
        var L = Math.max(T, hop), Lo = L / f, jn = Math.floor(Lo), piL = Math.PI / L;
        for (var jj = -jn; jj <= jn; jj++) {
            var kk = jj * f, w = 0.5 + 0.5 * Math.cos(piL * kk), pos = M0 + kk, ip = Math.floor(pos), fr = pos - ip;
            var a0 = inb[ip & m], a1 = inb[(ip + 1) & m], idx = (s + jj) & m;
            outb[idx] += w * (a0 + (a1 - a0) * fr); ws[idx] += w;
        }
        this.syn += hop;
    }
    for (i = 0; i < F; i++) {
        var o = (n0 + i - D) & m, wsum = ws[o];
        x[i] = wsum > 1e-3 ? outb[o] / Math.max(wsum, 0.35) : 0;
        outb[o] = 0; ws[o] = 0;
    }
};
function bq(type, f0, q, rate) {
    var w = 2 * Math.PI * Math.min(f0, rate * 0.45) / rate, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
    var lp = type === "lp";
    return { b0: (lp ? 1 - c : 1 + c) / 2 / a0, b1: (lp ? 1 - c : -(1 + c)) / a0, b2: (lp ? 1 - c : 1 + c) / 2 / a0,
             a1: -2 * c / a0, a2: (1 - al) / a0, x1: 0, x2: 0, y1: 0, y2: 0 };
}
function bqRun(f, v) { var y = f.b0 * v + f.b1 * f.x1 + f.b2 * f.x2 - f.a1 * f.y1 - f.a2 * f.y2; f.x2 = f.x1; f.x1 = v; f.y2 = f.y1; f.y1 = y; return y; }
// effects after the pitch / formant shift
function fxRun(st, x, F, p) {
    var rate = st.rate, wh = p.whisper, ring = p.ring, crush = p.crush, drive = p.drive, radio = p.radio, echo = p.echo, rev = p.reverb;
    if (!(wh || ring || crush || drive || radio || echo || rev)) return;
    var ringStep = 2 * Math.PI * 55 / rate, holdN = 1 + Math.round(crush * 10), levels = Math.pow(2, 16 - crush * 12);
    var g = 1 + drive * 25, tg = Math.tanh(g), eL = st.echo.length, eD = Math.round(rate * 0.28);
    for (var i = 0; i < F; i++) {
        var v = x[i];
        if (wh) v = v * (1 - wh) + v * (Math.random() * 2 - 1) * 1.7 * wh;
        if (ring) { st.ringPh += ringStep; if (st.ringPh > 6.2832) st.ringPh -= 6.2832; v = v * (1 - ring) + v * Math.sin(st.ringPh) * 1.4 * ring; }
        if (crush) { if (st.holdN++ % holdN === 0) st.hold = Math.round(v * levels) / levels; v = st.hold; }
        if (drive) v = Math.tanh(v * g) / tg;
        if (radio) { var rv = bqRun(st.lp, bqRun(st.hp, v)); rv = Math.tanh(rv * 2.2) * 0.8 + (Math.random() - 0.5) * 0.004; v = v * (1 - radio) + rv * radio; }
        if (echo) {
            var rd = st.echo[(st.ei - eD + eL) % eL];
            st.echo[st.ei] = v + rd * 0.4; st.ei = (st.ei + 1) % eL;
            v += rd * echo;
        }
        if (rev) {
            var acc = 0;
            for (var c = 0; c < 4; c++) {
                var cb = st.combs[c], out = cb.b[cb.i];
                cb.lp = out * 0.7 + cb.lp * 0.3;
                cb.b[cb.i] = v + cb.lp * 0.8; cb.i = (cb.i + 1) % cb.b.length;
                acc += out;
            }
            acc *= 0.25;
            for (var a = 0; a < 2; a++) {
                var ap = st.aps[a], bo = ap.b[ap.i], y = -acc * 0.6 + bo;
                ap.b[ap.i] = acc + bo * 0.6; ap.i = (ap.i + 1) % ap.b.length;
                acc = y;
            }
            v += acc * rev * 1.2;
        }
        x[i] = v;
    }
}

// ---- C side: feedback ring + speaker output mixer, per-app volume ----
var C_SRC = [
    "#include <gum/guminterceptor.h>",
    "extern int gettid(void);",
    "extern int AAudioStream_getChannelCount(void *);",
    "extern int AAudioStream_getFormat(void *);",
    "#define MON_N 32768",
    "#define MON_MASK (MON_N - 1)",
    /* all shared state lives in memory JS allocated (CModule's own globals aren't writable from JS) */
    "extern float mon_buf[MON_N];",
    "extern volatile unsigned mon_w, mon_r;",
    "extern volatile int mon_on, mon_go;",
    "extern volatile unsigned mon_need;",   /* samples to have ready before playing: one mic block + 10 ms */
    "extern volatile float mon_gain;",
    "extern volatile int out_n;",
    "extern int out_bytes[16], out_fs[16], out_bits[16];",   /* bits: 16, 32, 24 (8_24), 0 = float. bytes 0 = any size */
    "extern void *mon_owner;",
    "extern gint64 mon_owner_at;",
    "extern volatile int vol_n;",
    "extern int vol_tid[64], vol_name[64];",
    "extern float vol_val[64];",
    "extern volatile unsigned out_writes, vol_hits;",
    "",
    "static void mon_mix(void *self, char *buf, int frames, int ch, int bits) {",
    "  if (buf == 0 || ch < 1 || ch > 8) return;",
    "  gint64 now = g_get_monotonic_time();",
    "  if (mon_owner != self) { if (now - mon_owner_at < 200000) return; mon_owner = self; }",   /* one speaker stream only */
    "  mon_owner_at = now;",
    "  unsigned r = mon_r, w = mon_w, need = mon_need;",
    "  if (!mon_go) { if (w - r < need) return; mon_go = 1; }",
    "  if (w - r > 3 * need) r = w - need;",   /* fell behind (clock drift, a stall): catch up instead of staying late */
    "  float g = mon_gain;",
    "  int f, c;",
    "  for (f = 0; f < frames; f++) {",
    "    if (r == w) { mon_go = 0; break; }",
    "    float s = mon_buf[r & MON_MASK] * g; r++;",
    "    for (c = 0; c < ch; c++) {",
    "      int j = f * ch + c;",
    "      if (bits == 0) { float *p = (float *) buf; p[j] += s; }",
    "      else if (bits == 16) { short *p = (short *) buf; float v = p[j] + s * 32767.0f; p[j] = (short) (v > 32767.0f ? 32767.0f : v < -32768.0f ? -32768.0f : v); }",
    "      else { int *p = (int *) buf; float sc = bits == 24 ? 8388607.0f : 2147483647.0f; float v = (float) p[j] / sc + s;",
    "             v = v > 1.0f ? 1.0f : v < -1.0f ? -1.0f : v; p[j] = (int) (v * (sc - 128.0f)); }",
    "    }",
    "  }",
    "  mon_r = r;",
    "}",
    "",
    "void out_enter(GumInvocationContext *ic) {",
    "  out_writes++;",
    "  if (!mon_on) return;",
    "  int bytes = (int) (gsize) gum_invocation_context_get_nth_argument(ic, 2);",
    "  int i, k = -1, n = out_n;",
    "  for (i = 0; i < n; i++) if (out_bytes[i] == bytes || out_bytes[i] == 0) { k = i; break; }",
    "  if (k < 0) return;",
    "  int fs = out_fs[k], bits = out_bits[k];",
    "  mon_mix(gum_invocation_context_get_nth_argument(ic, 0), (char *) gum_invocation_context_get_nth_argument(ic, 1), bytes / fs, fs / (bits == 16 ? 2 : 4), bits);",
    "}",
    "",
    /* AudioStreamInternalPlay::write(this, const void *buffer, int frames, long timeout): in audioserver only AAudio's
       shared mixer calls it, with its own float buffer */
    "void aa_enter(GumInvocationContext *ic) {",
    "  out_writes++;",
    "  if (!mon_on) return;",
    "  void *self = gum_invocation_context_get_nth_argument(ic, 0);",
    "  if (AAudioStream_getFormat(self) != 2) return;",   /* AAUDIO_FORMAT_PCM_FLOAT */
    "  mon_mix(self, (char *) gum_invocation_context_get_nth_argument(ic, 1), (int) (gsize) gum_invocation_context_get_nth_argument(ic, 2), AAudioStream_getChannelCount(self), 0);",
    "}",
    "",
    /* AudioMixer::setParameter(this, int name, int target, int param, void *value):
       target RAMP_VOLUME 0x3002 / VOLUME 0x3003, param VOLUME0 0x4200 / VOLUME1 0x4201 / AUXLEVEL 0x4210 */
    "void vol_enter(GumInvocationContext *ic) {",
    "  int n = vol_n;",
    "  if (!n) return;",
    "  int target = (int) (gsize) gum_invocation_context_get_nth_argument(ic, 2);",
    "  if (target != 0x3002 && target != 0x3003) return;",
    "  int param = (int) (gsize) gum_invocation_context_get_nth_argument(ic, 3);",
    "  if (param != 0x4200 && param != 0x4201 && param != 0x4210) return;",
    "  int name = (int) (gsize) gum_invocation_context_get_nth_argument(ic, 1);",
    "  int tid = 0, i;",
    "  for (i = 0; i < n; i++) {",
    "    if (vol_name[i] != name) continue;",
    "    if (vol_tid[i]) { if (!tid) tid = gettid(); if (vol_tid[i] != tid) continue; }",
    "    float *v = (float *) gum_invocation_context_get_nth_argument(ic, 4);",
    "    if (v) { *v = *v * vol_val[i]; vol_hits++; }",
    "    return;",
    "  }",
    "}",
].join("\n");
var CM = null;
var SH = {};
[["mon_buf", 32768 * 4], ["mon_w", 4], ["mon_r", 4], ["mon_on", 4], ["mon_go", 4], ["mon_need", 4], ["mon_gain", 4], ["out_n", 4], ["out_bytes", 64], ["out_fs", 64],
 ["out_bits", 64], ["vol_n", 4], ["vol_tid", 256], ["vol_name", 256], ["vol_val", 256], ["out_writes", 4], ["vol_hits", 4], ["mon_owner", 8], ["mon_owner_at", 8]]
    .forEach(function (v) { SH[v[0]] = Memory.alloc(v[1]); });   // Memory.alloc is zeroed
try {
    var syms = { gettid: Module.getGlobalExportByName("gettid") };
    ["AAudioStream_getChannelCount", "AAudioStream_getFormat"].forEach(function (n) { syms[n] = Module.findGlobalExportByName(n) || syms.gettid; });   // stand-in: aa_enter isn't attached without them
    for (var sk in SH) syms[sk] = SH[sk];
    var cm = new CModule(C_SRC, syms);
    CM = { cm: cm, out_enter: cm.out_enter, aa_enter: cm.aa_enter, vol_enter: cm.vol_enter };
    for (var sk2 in SH) CM[sk2] = SH[sk2];
} catch (e) { say("error: C hooks didn't compile, no feedback / app volume: " + e); }
function cS32(sym, i, v) { CM[sym].add(i * 4).writeS32(v); }

// ---- the mic processor ----
function active() { return !!S.pcm || VC.on || MONC.on || VC.muteMic || VC.gain !== 1 || VC.gate > 0; }
var MON_RATE = 48000;
// interleaved ch channels, 16 / 24-in-32 / 32 bit ints or float
function proc(ptr, frames, ch, bits, rate, st, key) {
    var now = Date.now();
    // the voice changer / feedback follow one stream (a game and party chat recording at once would feed back twice)
    var lead = !S.owner || S.owner === key || now - S.ownerAt > 400;
    if (lead) { S.owner = key; S.ownerAt = now; }
    var isFloat = bits === 0, bps = bits === 16 ? 2 : 4, n = frames * ch, i, c;
    var ab = ptr.readByteArray(n * bps);
    var a = bits === 16 ? new Int16Array(ab) : isFloat ? new Float32Array(ab) : new Int32Array(ab);
    var scale = bits === 16 ? 32767 : bits === 24 ? 8388607 : isFloat ? 1 : 2147483647;
    if (S.xb.length < frames) S.xb = new Float32Array(frames * 2);
    var x = S.xb, gain = VC.gain;
    for (i = 0; i < frames; i++) { var acc = 0; for (c = 0; c < ch; c++) acc += a[i * ch + c]; x[i] = acc / ch / scale * gain; }
    if (!st.v || st.v.rate !== rate) st.v = new Voice(rate);
    var v = st.v;
    if (VC.gate > 0) {
        var thr = VC.gate;
        for (i = 0; i < frames; i++) {
            var av = Math.abs(x[i]);
            v.env = av > v.env ? av : v.env * 0.9995;
            v.gg += ((v.env > thr ? 1 : 0) - v.gg) * (v.env > thr ? 0.02 : 0.0008);
            x[i] *= v.gg;
        }
    }
    if (VC.on) {
        if (VC.pitch !== 0 || VC.formant !== 1 || VC.mono || VC.shake > 0)
            v.run(x, frames, { p: Math.pow(2, VC.pitch / 12), f: VC.formant, mono: VC.mono, monoHz: VC.monoHz, shake: VC.shake });
        fxRun(v, x, frames, VC);
    }
    var src = st.done ? null : S.pcm, mute = VC.muteMic || (src && S.mute);
    var step = S.srcRate / rate, L = src ? src.length : 0, cur = st.cur, vol = S.vol;
    var mon = MONC.on && CM && lead, mx = mon ? monScratch(frames) : null, monS = MONC.sounds;
    for (i = 0; i < frames; i++) {
        var s = 0;
        if (src) {
            var k = cur | 0;
            if (k < L - 1) { var t = cur - k; s = (src[k] + (src[k + 1] - src[k]) * t) * vol; }
            else if (k < L) s = src[k] * vol;
            cur += step;
            if (cur >= L) { if (S.loop) cur = 0; else { src = null; st.done = true; finishIfAllDone(); } }
        }
        var voice = mute ? 0 : x[i], y = voice + s;
        if (y > 0.95 || y < -0.95) y = Math.tanh(y);
        if (mx) mx[i] = monS ? y : voice;
        for (c = 0; c < ch; c++) a[i * ch + c] = isFloat ? y : Math.round(y * scale);
    }
    st.cur = cur;
    ptr.writeByteArray(ab);
    S.mixed++;
    if (mx) monPush(mx, frames, rate);
}
var MS = null, MSO = null;
function monScratch(F) { if (!MS || MS.length < F) MS = new Float32Array(F * 2); return MS; }
// resample to the speaker rate and append to the C ring
function monPush(x, F, rate) {
    var step = rate / MON_RATE, outN = Math.floor(F / step);
    if (!MSO || MSO.length < outN + 4) MSO = new Float32Array(outN * 2 + 8);
    for (var i = 0; i < outN; i++) {
        var pos = i * step, k = pos | 0, t = pos - k, a = x[k], b = k + 1 < F ? x[k + 1] : a;
        MSO[i] = a + (b - a) * t;
    }
    var w = CM.mon_w.readU32(), base = CM.mon_buf, first = Math.min(outN, 32768 - (w & 32767));
    base.add((w & 32767) * 4).writeByteArray(MSO.buffer.slice(0, first * 4));
    if (first < outN) base.writeByteArray(MSO.buffer.slice(first * 4, outN * 4));
    CM.mon_need.writeU32(outN + 480);
    CM.mon_w.writeU32((w + outN) >>> 0);
}

// the sound ends once every stream that recorded in the last second has played it all
function finishIfAllDone() {
    var now = Date.now();
    for (var k in S.streams) { var t = S.streams[k]; if (!t.done && now - t.at < 1000) return; }
    S.pcm = null; say("done");
}

// RecordThread reads each block straight from the HAL stream: StreamInHalHidl::read(buffer, bytes, size_t* read)
// (StreamInHalAidl on newer firmware). It isn't exported, but frida finds it in the library's MiniDebugInfo symbols.
// The stream doesn't say its format there, so vrfrida sends a table from dumpsys media.audio_flinger:
// HAL buffer size -> [frame size, audio_format_t]. A block whose size isn't in it is left alone, and the mix never
// touches more than the bytes the HAL actually returned. The speaker side (StreamOutHal*::write) works the same way.
var BITS = { 1: 16, 3: 32, 4: 24, 5: 0 };   // AUDIO_FORMAT_PCM_16_BIT, PCM_32_BIT, PCM_8_24_BIT, PCM_FLOAT (0 = float)
S.sizes = {}; S.fmt = ""; S.skipped = "";
function findHal(re) {
    var mods = Process.enumerateModules().filter(function (m) { return /^libaudiohal(@[0-9.]+|@aidl|_aidl)?\.so$/.test(m.name); });
    for (var i = 0; i < mods.length; i++) {
        var syms = [];
        try { syms = mods[i].enumerateSymbols(); } catch (e) { }
        for (var j = 0; j < syms.length; j++)
            if (re.test(syms[j].name)) return { at: syms[j].address, where: mods[i].name + " " + syms[j].name };
    }
    return null;
}
var hal = findHal(/^_ZN7android15StreamInHal(Hidl|Aidl)4readEPvmPm$/);
if (!hal) say("error: StreamInHal*::read not found in libaudiohal, can't hook the mic");
else Interceptor.attach(hal.at, {
    onEnter: function (args) { this.st = args[0].toString(); this.buf = args[1]; this.bytes = args[2].toUInt32(); this.got = args[3]; },
    onLeave: function (ret) {
        S.reads++; S.lastRead = Date.now();
        if (!active()) return;
        try {
            if (ret.toInt32() !== 0 || !this.got || this.got.isNull()) return;
            var n = this.got.readU64().toNumber(), f = S.sizes[this.bytes] || S.sizes["*"];
            if (!f) { if (S.skipped !== "" + this.bytes) { S.skipped = "" + this.bytes; say("unknown block size " + this.bytes + ", not touching it (press Play / Load hook again to re-read the format)"); } return; }
            var fs = f[0], bits = BITS[f[1]], rate = f[2] || 48000;
            if (bits === undefined) return;
            var ch = fs / (bits === 16 ? 2 : 4);
            if (ch < 1 || ch > 8 || ch !== Math.floor(ch)) return;
            var frames = Math.floor(Math.min(n, this.bytes) / fs);
            var desc = rate + "Hz/" + ch + "ch/" + (bits || "float");
            var st = S.streams[this.st];
            if (!st) { st = S.streams[this.st] = { cur: 0, done: !S.pcm, at: 0, fmt: "", v: null }; }
            st.at = Date.now();
            if (st.fmt !== desc) { st.fmt = desc; S.fmt = desc; say("mic stream " + this.st + ": " + desc); }   // once per stream
            proc(this.buf, frames, ch, bits, rate, st, this.st);
        } catch (e) { S.pcm = null; S.err = String(e); say("mic processing failed: " + e); }
    },
});
var halOut = CM ? findHal(/^_ZN7android16StreamOutHal(Hidl|Aidl)5writeEPKvmPm$/) : null;
if (halOut) Interceptor.attach(halOut.at, { onEnter: CM.out_enter });
var aaOut = CM && Module.findGlobalExportByName("AAudioStream_getChannelCount") && Module.findGlobalExportByName("AAudioStream_getFormat")
    ? Module.findGlobalExportByName("_ZN6aaudio23AudioStreamInternalPlay5writeEPKvil") : null;
if (aaOut) Interceptor.attach(aaOut, { onEnter: CM.aa_enter });
if (CM && !halOut && !aaOut) say("no speaker output found: no feedback");
var mixSet = null;
try { mixSet = Process.getModuleByName("libaudioprocessing.so").findExportByName("_ZN7android10AudioMixer12setParameterEiiiPv"); } catch (e) { }
if (CM && !mixSet) say("AudioMixer::setParameter not found: no per-app volume");
if (CM && mixSet) Interceptor.attach(mixSet, { onEnter: CM.vol_enter });

function setOuts(outs) {
    if (!CM) return;
    var i = 0;
    for (var k in outs) {
        if (i >= 16) break;
        var f = outs[k], bits = BITS[f[1]];
        if (bits === undefined) continue;
        cS32("out_bytes", i, k === "*" ? 0 : +k); cS32("out_fs", i, f[0]); cS32("out_bits", i, bits);
        if (f[2]) MON_RATE = f[2];
        i++;
    }
    CM.out_n.writeS32(i);
}
function setAppVol(list) {
    if (!CM) return;
    CM.vol_n.writeS32(0);
    var n = Math.min(64, list.length);
    for (var i = 0; i < n; i++) { cS32("vol_tid", i, list[i][0] | 0); cS32("vol_name", i, list[i][1] | 0); CM.vol_val.add(i * 4).writeFloat(+list[i][2]); }
    CM.vol_n.writeS32(n);
}

rpc.exports = {
    onFridaStdin: function (line) {
        line = line.trim();
        if (!line) return;
        var m;
        try { m = JSON.parse(line); } catch (e) { say("bad command: " + line.slice(0, 60)); return; }
        switch (m.cmd) {
            case "fmt":
                S.sizes = m.sizes || {}; say("formats " + JSON.stringify(S.sizes));
                if (m.outs) { setOuts(m.outs); say("speaker formats " + JSON.stringify(m.outs)); }
                break;
            case "load": S.load = new Float32Array(Math.max(1024, m.samples | 0)); S.loadLen = 0; S.loadRate = m.rate | 0 || 24000; break;
            case "chunk": chunk(String(m.b64 || "")); break;
            case "play":
                if (S.load) { S.pcm = S.load.subarray(0, S.loadLen); S.srcRate = S.loadRate; S.load = null; }
                if (!S.pcm) { say("nothing loaded"); break; }
                for (var k in S.streams) { S.streams[k].cur = 0; S.streams[k].done = false; }
                say("playing " + (S.pcm.length / S.srcRate).toFixed(1) + " s" + (Date.now() - S.lastRead > 1000 ? " (no app is recording the mic right now: it plays once one does)" : ""));
                break;
            case "stop": S.pcm = null; S.load = null; say("stopped"); break;
            case "set":
                if (m.vol !== undefined) S.vol = +m.vol;
                if (m.mute !== undefined) S.mute = !!m.mute;
                if (m.loop !== undefined) S.loop = !!m.loop;
                break;
            case "vc":
                for (var key in VC) if (m[key] !== undefined) VC[key] = typeof VC[key] === "boolean" ? !!m[key] : +m[key];
                say("voice " + (VC.on ? "on: pitch " + VC.pitch + " formant " + VC.formant : "off") + (VC.gain !== 1 ? " gain " + VC.gain : "") + (VC.muteMic ? " (voice muted)" : ""));
                break;
            case "mon":
                if (m.on !== undefined) MONC.on = !!m.on;
                if (m.vol !== undefined) MONC.vol = +m.vol;
                if (m.sounds !== undefined) MONC.sounds = !!m.sounds;
                if (CM) { CM.mon_gain.writeFloat(MONC.vol); CM.mon_go.writeS32(0); CM.mon_r.writeU32(CM.mon_w.readU32()); CM.mon_on.writeS32(MONC.on ? 1 : 0); }
                say("feedback " + (MONC.on ? "on, volume " + MONC.vol : "off"));
                break;
            case "appvol":
                setAppVol(m.list || []);
                say("app volume: " + (m.list || []).length + " tracks");
                break;
            case "status":
                say("status reads=" + S.reads + " mixed=" + S.mixed + " recording=" + (Date.now() - S.lastRead < 1000) + " playing=" + !!S.pcm +
                    " streams=" + Object.keys(S.streams).map(function (k) { return S.streams[k].fmt; }).join(",") +
                    (CM ? " speakerWrites=" + CM.out_writes.readU32() + " volHits=" + CM.vol_hits.readU32() : "") + (S.err ? " err=" + S.err : ""));
                break;
        }
    },
};
say("ready (" + (hal ? hal.where : "no mic hook") + (halOut ? ", speaker " + halOut.where.split(" ")[0] : "") + (aaOut ? ", AAudio mixer" : "") + (mixSet ? ", mixer" : "") + ")");
