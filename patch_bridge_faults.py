#!/usr/bin/env python3
"""Make frida-il2cpp-bridge's calls into GAME CODE propagate faults instead of stealing them.

Frida's default NativeFunction mode ("steal") turns any SIGSEGV inside a call into a JS exception by longjmp-ing out
of it. Android's Java runtime raises SIGSEGV on purpose (implicit null / stack checks) and Unity calls into Java on
the main thread, so a stolen fault skips ART's cleanup and leaves the thread's managed-stack record pointing at dead
stack. Unity reuses that stack for float math and the next GC dies in art::StackVisitor::WalkStack, reading a float
as an ArtMethod* (Murder Mystery / Buddy Beatdown / UnityTag tombstones, 2026-11). frida-java-bridge uses
'propagate' for every ART-facing call for the same reason.

v2: only calls that run managed / game code propagate (Method.invoke, il2cpp_runtime_invoke / object_init /
class_init, Application internal calls). The il2cpp runtime API (il2cpp_object_get_class, class / field lookups...)
never enters Java, so it keeps stealing: a null or stale pointer there stays a JS error instead of killing the game
(v1 propagated everything and il2cpp_object_get_class(NULL) crashed Murder Mystery).

globalThis.__il2cppStealFaults = true (set before the bridge loads) makes everything steal again.
Idempotent, upgrades v1 bridges. Usage: patch_bridge_faults.py <bridge.js> [...]
The questapp does the same edit at launch (Bridge.upgradeFaults); keep the two in sync.
"""
import sys

MARK = "__il2cppNF2"
HEADER = '''"use strict";
// Mods patch v2 (questapp/patch_bridge_faults.py, __il2cppNF2): calls into game code propagate faults to Android
// instead of Frida stealing them; a stolen ART fault corrupts the Unity main thread's managed stack and crashes the
// next GC. The il2cpp runtime API keeps stealing so null pointers stay JS errors.
// globalThis.__il2cppStealFaults = true before the bridge loads restores Frida's default everywhere.
var __il2cppNF = globalThis.__il2cppStealFaults ? {} : { exceptions: "propagate" };
var __il2cppNFX = function (n) { return /runtime_invoke|runtime_object_init|runtime_class_init/.test(n) ? __il2cppNF : {}; };
globalThis.__il2cppNF = __il2cppNF;
'''
V1_HEADER_START = '"use strict";\n// Mods patch (questapp/patch_bridge_faults.py)'
EXPORTS = ('new NativeFunction(handle ?? NULL, retType, argTypes);',
           'new NativeFunction(handle ?? NULL, retType, argTypes, __il2cppNFX(exportName));')
EXPORTS_V1 = 'new NativeFunction(handle ?? NULL, retType, argTypes, __il2cppNF);'
SITES = [
    ('new NativeFunction(handle, "pointer", []);', 'new NativeFunction(handle, "pointer", [], __il2cppNF);'),
    ('new NativeFunction(this.virtualAddress, this.returnType.fridaAlias, this.fridaSignature);',
     'new NativeFunction(this.virtualAddress, this.returnType.fridaAlias, this.fridaSignature, __il2cppNF);'),
]
OPTIONAL = [   # only in the Mods copy (safe-invoke patch)
    ('new NativeFunction(p, "pointer", ["pointer", "pointer", "pointer", "pointer"]) : undefined;',
     'new NativeFunction(p, "pointer", ["pointer", "pointer", "pointer", "pointer"], __il2cppNF) : undefined;'),
]


def _strip_header(s: str) -> str:
    """drop a v1 header (everything up to and including its globalThis line)"""
    if s.startswith(V1_HEADER_START):
        end = s.index("globalThis.__il2cppNF = __il2cppNF;\n") + len("globalThis.__il2cppNF = __il2cppNF;\n")
        return '"use strict";\n' + s[end:]
    return s


def patch(s: str) -> str:
    if MARK in s:
        return s
    s = _strip_header(s)
    if not s.startswith('"use strict";\n'):
        raise SystemExit("bridge doesn't start with \"use strict\" (layout changed)")
    s = HEADER + s[len('"use strict";\n'):]
    if EXPORTS_V1 in s:
        s = s.replace(EXPORTS_V1, EXPORTS[1])
    elif s.count(EXPORTS[0]) == 1:
        s = s.replace(EXPORTS[0], EXPORTS[1])
    else:
        raise SystemExit("couldn't find the exports NativeFunction site")
    for a, b in SITES:
        if b in s:
            continue
        if s.count(a) != 1:
            raise SystemExit("couldn't find NativeFunction site: " + a)
        s = s.replace(a, b)
    for a, b in OPTIONAL:
        if b not in s:
            s = s.replace(a, b)
    return s


if __name__ == "__main__":
    for p in sys.argv[1:]:
        src = open(p, encoding="utf-8").read()
        out = patch(src)
        if out != src:
            open(p, "w", encoding="utf-8").write(out)
            print("   patched " + p + ": game-code calls propagate faults (v2)")
        else:
            print("   " + p + " already patched")
