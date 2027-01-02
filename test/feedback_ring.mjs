// feedback in assets/sysmic.js: compiles its real C mixer with gcc and plays 60 s of steady mic through it, with every mic
// block a little late and one 150 ms stall. Fails if it's choppy, stays late, or AAudio's float path doesn't get the sound.
//   node test/feedback_ring.mjs [sysmic.js]
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { tmpdir } from "node:os";
import { join } from "node:path";

const js = readFileSync(process.argv[2] || new URL("../assets/sysmic.js", import.meta.url), "utf8");
const src = new Function(js.slice(js.indexOf("var C_SRC = ["), js.indexOf("var CM = null;")) + "return C_SRC;")();
const need = /mon_need\.writeU32\(outN \+ (\d+)\)/.exec(js), aa = src.includes("aa_enter");
const dir = mkdtempSync(join(tmpdir(), "ring-"));
let bad = false;
try {
	for (const path of aa ? ["out_enter", "aa_enter"] : ["out_enter"]) {
		const flt = path === "aa_enter";
		writeFileSync(join(dir, "t.c"), `
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
typedef long long gint64; typedef unsigned long gsize;
typedef struct { void *a[5]; } GumInvocationContext;
static gint64 T = 1000000;
static gint64 g_get_monotonic_time(void) { return T; }
static void *gum_invocation_context_get_nth_argument(GumInvocationContext *c, int i) { return c->a[i]; }
int AAudioStream_getChannelCount(void *s) { return 2; }
int AAudioStream_getFormat(void *s) { return 2; }
int gettid(void);
${src.split("\n").filter(l => !/#include|gettid\(void\)|AAudioStream_\w+\(void \*\);/.test(l)).join("\n").replace(/extern /g, "")}
int main(void) {
  static int out[192 * 2]; int self, gaps = 0, heard = 0, late = 0; long sum = 0;
  mon_on = 1; mon_gain = 1; out_n = 1; out_bytes[0] = 1536; out_fs[0] = 8; out_bits[0] = 32;
  gint64 due = T, next = T; int blocks = 0; srand(1);
  for (int k = 0; k < 15000; k++, T += 4000) {
    while (next <= T) {
      for (int i = 0; i < 960; i++) mon_buf[(mon_w + i) & MON_MASK] = 0.5f;
      ${need ? `mon_need = 960 + ${need[1]};` : ""} mon_w += 960; blocks++;
      due += 20000; next = due + rand() % 8000 + (blocks == 1000 ? 150000 : 0);   /* the backlog then arrives at once */
    }
    memset(out, 0, sizeof out);
    GumInvocationContext c = {{ &self, out, (void *) ${flt ? 192 : 1536} }}; ${path}(&c);
    int on = out[0] != 0 && out[191 * 2 + 1] != 0;
    if (k > 50) { heard += on; gaps += !on; }
    if (k > 10000) { sum += mon_w - mon_r; late++; }
  }
  printf("%d %d %ld", gaps, heard, sum / late / 48);
}`);
		execFileSync("gcc", ["-w", "-o", join(dir, "t"), join(dir, "t.c")]);
		const [gaps, heard, ms] = execFileSync(join(dir, "t")).toString().split(" ").map(Number);
		console.log(`${path}: ${gaps} silent of ${gaps + heard} speaker writes, ${ms} ms late after a stall`);
		if (gaps > 60 || ms > 60) bad = true;
	}
} finally { rmSync(dir, { recursive: true }); }
if (!aa) { console.log("no AAudio hook: silent on headsets that play through it"); bad = true; }
if (bad) { console.error("FAILED"); process.exitCode = 1; }
