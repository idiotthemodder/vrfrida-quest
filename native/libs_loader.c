// libvrfrida-libs.so: put into patched games (NoRoot.java). libmain.so needs it, so it runs before Unity starts, on the thread
// that is in System.loadLibrary. Loads the libs written into `list` at patch time the way System.loadLibrary does:
// dlopen, then JNI_OnLoad (ByNameModding mods start there). No Frida in here.
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>

// NoRoot.libsLoader() writes "<name>\n<name>\n" after the marker
__attribute__((used)) static volatile char list[8192] = "VRFRIDA-LIBS:";
static FILE *out[2];

static void say(const char *f, ...) {
    char b[1024];
    va_list a;
    va_start(a, f); vsnprintf(b, sizeof b, f, a); va_end(a);
    __android_log_write(ANDROID_LOG_INFO, "vrfrida-libs", b);
    for (int i = 0; i < 2; i++) if (out[i]) { fprintf(out[i], "%s\n", b); fflush(out[i]); }
}

static JavaVM *vm(void) {
    void *h = dlopen("libnativehelper.so", RTLD_NOW);
    jint (*get)(JavaVM **, jsize, jsize *) = h ? dlsym(h, "JNI_GetCreatedJavaVMs") : dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs");
    JavaVM *v = NULL;
    jsize n = 0;
    return get && get(&v, 1, &n) == JNI_OK && n > 0 ? v : NULL;
}

__attribute__((constructor)) static void start(void) {
    char pkg[256] = "", path[512], names[sizeof list];
    FILE *c = fopen("/proc/self/cmdline", "r");
    if (c) { fgets(pkg, sizeof pkg, c); fclose(c); }
    pkg[strcspn(pkg, ":")] = 0;
    snprintf(path, sizeof path, "/storage/emulated/0/Android/obb/%s/vrfrida-libs.log", pkg);
    out[0] = fopen(path, "w");
    snprintf(path, sizeof path, "/storage/emulated/0/Android/data/%s/files/vrfrida-libs.log", pkg);
    out[1] = fopen(path, "w");

    for (size_t i = 0; i < sizeof names; i++) names[i] = list[i];
    names[sizeof names - 1] = 0;
    JavaVM *v = vm();
    JNIEnv *env = NULL;
    if (!v || (*v)->GetEnv(v, (void **) &env, JNI_VERSION_1_6) != JNI_OK) say("no JavaVM on this thread, libs load but JNI_OnLoad isn't called");
    char *save = NULL;
    for (char *n = strtok_r(strchr(names, ':') + 1, "\n", &save); n; n = strtok_r(NULL, "\n", &save)) {
        void *h = dlopen(n, RTLD_NOW);
        if (!h) { say("FAILED %s: %s", n, dlerror()); continue; }
        say("loaded %s", n);
        jint (*onload)(JavaVM *, void *) = dlsym(h, "JNI_OnLoad");
        if (!onload || !env || !strcmp(n, "libfrida-gadget.so")) continue;   // Gadget starts by itself
        say("JNI_OnLoad of %s", n);   // before the call: the last line names the lib if it crashes the game
        say("  returned 0x%x", onload(v, NULL));
        if ((*env)->ExceptionCheck(env)) { say("  it left a Java exception (see logcat)"); (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
    }
    for (int i = 0; i < 2; i++) if (out[i]) { fclose(out[i]); out[i] = NULL; }
}
