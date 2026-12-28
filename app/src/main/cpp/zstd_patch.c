/*
 * HerdrDroid 2.3.10: bounded zstd prefix-mode ("--patch-from") reconstruction.
 *
 * The patch is a zstd frame produced by `zstd --patch-from=<installed> <target>`. This reader
 * references the installed APK as the prefix and streams the frame into a caller-supplied buffer,
 * so Kotlin bounds the output, checks cancellation and hashes the result. The prefix is mapped
 * whole, as zstd's own CLI does; ZSTD_DCtx_setMaxWindowSize bounds the decoder's own window.
 */
#include <jni.h>
#include <zstd.h>

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

typedef struct {
    ZSTD_DCtx *dctx;
    FILE *in;
    unsigned char *inBuf;
    size_t inCap;
    size_t inLen;
    size_t inPos;
    unsigned char *prefix;
    size_t prefixSize;
    int prefixFd;
    int finished;
    unsigned long long declaredSize;
} patch_ctx;

static void throw_io(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls != NULL) (*env)->ThrowNew(env, cls, msg);
}

static char *jstring_copy(JNIEnv *env, jstring s) {
    const char *p = (*env)->GetStringUTFChars(env, s, NULL);
    if (p == NULL) return NULL;
    char *copy = strdup(p);
    (*env)->ReleaseStringUTFChars(env, s, p);
    return copy;
}

static void ctx_free(patch_ctx *c) {
    if (c == NULL) return;
    if (c->dctx != NULL) ZSTD_freeDStream(c->dctx);
    if (c->in != NULL) fclose(c->in);
    free(c->inBuf);
    if (c->prefix != NULL && c->prefixSize > 0) munmap(c->prefix, c->prefixSize);
    if (c->prefixFd >= 0) close(c->prefixFd);
    free(c);
}

JNIEXPORT jlong JNICALL
Java_com_billmongan_herdrdroid_update_ZstdPatchReader_nativeBegin(
        JNIEnv *env, jobject self, jstring prefix, jstring patch, jlong maxWindow) {
    (void)self;
    char *prefixPath = jstring_copy(env, prefix);
    char *patchPath = jstring_copy(env, patch);
    patch_ctx *c = (patch_ctx *)calloc(1, sizeof(patch_ctx));
    if (c == NULL) {
        free(prefixPath);
        free(patchPath);
        throw_io(env, "zstd patch: out of memory");
        return 0;
    }
    c->prefixFd = -1;

    c->prefixFd = open(prefixPath, O_RDONLY);
    if (c->prefixFd < 0) {
        char msg[256];
        snprintf(msg, sizeof(msg), "zstd patch: cannot open prefix: %s", strerror(errno));
        goto fail;
    }
    struct stat st;
    if (fstat(c->prefixFd, &st) != 0 || st.st_size < 0) {
        char msg[256];
        snprintf(msg, sizeof(msg), "zstd patch: cannot stat prefix: %s", strerror(errno));
        goto fail;
    }
    c->prefixSize = (size_t)st.st_size;
    if (c->prefixSize > 0) {
        c->prefix = (unsigned char *)mmap(NULL, c->prefixSize, PROT_READ, MAP_PRIVATE, c->prefixFd, 0);
        if (c->prefix == MAP_FAILED) {
            c->prefix = NULL;
            char msg[256];
            snprintf(msg, sizeof(msg), "zstd patch: cannot map prefix: %s", strerror(errno));
            goto fail;
        }
    }

    c->in = fopen(patchPath, "rb");
    if (c->in == NULL) {
        char msg[256];
        snprintf(msg, sizeof(msg), "zstd patch: cannot open patch: %s", strerror(errno));
        goto fail;
    }
    c->inCap = (size_t)ZSTD_DStreamInSize();
    c->inBuf = (unsigned char *)malloc(c->inCap);
    if (c->inBuf == NULL) {
        throw_io(env, "zstd patch: out of memory");
        goto fail;
    }

    c->dctx = ZSTD_createDStream();
    if (c->dctx == NULL) {
        throw_io(env, "zstd patch: cannot create the decoder");
        goto fail;
    }
    size_t r = ZSTD_DCtx_setMaxWindowSize(c->dctx, (size_t)maxWindow);
    if (ZSTD_isError(r)) {
        throw_io(env, "zstd patch: cannot set the window limit");
        goto fail;
    }
    r = ZSTD_DCtx_reset(c->dctx, ZSTD_reset_session_only);
    if (ZSTD_isError(r)) {
        throw_io(env, "zstd patch: cannot reset the decoder");
        goto fail;
    }
    r = ZSTD_DCtx_refPrefix(c->dctx, c->prefix, c->prefixSize);
    if (ZSTD_isError(r)) {
        throw_io(env, "zstd patch: cannot reference the prefix");
        goto fail;
    }

    /* Read the frame header once, to refuse a window over the limit before any output. */
    unsigned char head[18];
    size_t got = fread(head, 1, sizeof(head), c->in);
    ZSTD_FrameHeader zfh;
    size_t h = ZSTD_getFrameHeader(&zfh, head, got);
    if (ZSTD_isError(h)) {
        throw_io(env, "zstd patch: the patch is not a zstd frame");
        goto fail;
    }
    if (h > 0) {
        throw_io(env, "zstd patch: the frame header is truncated");
        goto fail;
    }
    if (zfh.windowSize > (unsigned long long)maxWindow) {
        throw_io(env, "zstd patch: the decoder window is over the limit");
        goto fail;
    }
    c->declaredSize = zfh.frameContentSize;
    if (fseek(c->in, 0, SEEK_SET) != 0) {
        throw_io(env, "zstd patch: cannot rewind the patch");
        goto fail;
    }

    free(prefixPath);
    free(patchPath);
    return (jlong)(intptr_t)c;

fail:
    free(prefixPath);
    free(patchPath);
    ctx_free(c);
    return 0;
}

JNIEXPORT jlong JNICALL
Java_com_billmongan_herdrdroid_update_ZstdPatchReader_nativeDeclaredSize(
        JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    patch_ctx *c = (patch_ctx *)(intptr_t)handle;
    if (c == NULL) return -1;
    return (jlong)c->declaredSize;
}

JNIEXPORT jint JNICALL
Java_com_billmongan_herdrdroid_update_ZstdPatchReader_nativeStep(
        JNIEnv *env, jobject self, jlong handle, jbyteArray out) {
    (void)self;
    patch_ctx *c = (patch_ctx *)(intptr_t)handle;
    if (c == NULL) return 0;
    if (c->finished) return 0;
    jbyte *dst = (*env)->GetByteArrayElements(env, out, NULL);
    if (dst == NULL) return 0;
    ZSTD_outBuffer o;
    o.dst = dst;
    o.size = (size_t)(*env)->GetArrayLength(env, out);
    o.pos = 0;
    while (o.pos < o.size) {
        if (c->inPos == c->inLen) {
            c->inLen = fread(c->inBuf, 1, c->inCap, c->in);
            c->inPos = 0;
            if (c->inLen == 0) {
                (*env)->ReleaseByteArrayElements(env, out, dst, JNI_ABORT);
                throw_io(env, "zstd patch: the patch ended before the frame did");
                return -1;
            }
        }
        ZSTD_inBuffer i;
        i.src = c->inBuf;
        i.size = c->inLen;
        i.pos = c->inPos;
        size_t r = ZSTD_decompressStream(c->dctx, &o, &i);
        c->inPos = i.pos;
        if (ZSTD_isError(r)) {
            (*env)->ReleaseByteArrayElements(env, out, dst, JNI_ABORT);
            throw_io(env, "zstd patch: the frame is corrupt");
            return -1;
        }
        if (r == 0) {
            c->finished = 1;
            break;
        }
    }
    (*env)->ReleaseByteArrayElements(env, out, dst, 0);
    return (jint)o.pos;
}

JNIEXPORT void JNICALL
Java_com_billmongan_herdrdroid_update_ZstdPatchReader_nativeClose(
        JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    ctx_free((patch_ctx *)(intptr_t)handle);
}
