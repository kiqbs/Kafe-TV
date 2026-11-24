#include <jni.h>
#include <ctype.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "playfair/playfair.h"
#include "ed25519/ed25519.h"
#include "mdnsd/mdnsd.h"
#include "fairplay_tables.h"

extern int curve25519_donna(uint8_t *mypublic, const uint8_t *secret, const uint8_t *basepoint);

static pthread_mutex_t g_mdnsd_lock = PTHREAD_MUTEX_INITIALIZER;
static mdnsd_t *g_mdnsd = NULL;

static void sanitize_host(const char *name, char *dst, size_t dst_len) {
    char clean[128];
    size_t j = 0;
    for (size_t i = 0; name[i] && j + 1 < sizeof(clean); i++) {
        unsigned char c = (unsigned char)name[i];
        if (isalnum(c)) {
            clean[j++] = (char)tolower(c);
        } else if (j > 0 && clean[j - 1] != '-') {
            clean[j++] = '-';
        }
    }
    while (j > 0 && clean[j - 1] == '-') j--;
    clean[j] = '\0';
    snprintf(dst, dst_len, "%s.local", j > 0 ? clean : "kafetv");
}

JNIEXPORT jint JNICALL
Java_io_kafetv_AirPlayCrypto_mdnsStart(JNIEnv *env, jclass cls,
        jstring nameStr, jstring hwHexStr, jstring deviceIdColonStr, jstring pkHexStr,
        jint raopPort, jint airplayPort) {
    (void)cls;
    if (!nameStr || !hwHexStr || !deviceIdColonStr || !pkHexStr) return -1;

    const char *name = (*env)->GetStringUTFChars(env, nameStr, NULL);
    const char *hwHex = (*env)->GetStringUTFChars(env, hwHexStr, NULL);
    const char *deviceId = (*env)->GetStringUTFChars(env, deviceIdColonStr, NULL);
    const char *pkHex = (*env)->GetStringUTFChars(env, pkHexStr, NULL);
    if (!name || !hwHex || !deviceId || !pkHex) {
        if (name) (*env)->ReleaseStringUTFChars(env, nameStr, name);
        if (hwHex) (*env)->ReleaseStringUTFChars(env, hwHexStr, hwHex);
        if (deviceId) (*env)->ReleaseStringUTFChars(env, deviceIdColonStr, deviceId);
        if (pkHex) (*env)->ReleaseStringUTFChars(env, pkHexStr, pkHex);
        return -1;
    }

    pthread_mutex_lock(&g_mdnsd_lock);
    if (g_mdnsd) {
        mdnsd_t *old = g_mdnsd;
        g_mdnsd = NULL;
        mdnsd_destroy(old);
    }

    char host[MDNSD_MAX_NAME];
    sanitize_host(name, host, sizeof(host));
    mdnsd_t *inst = mdnsd_init(host);
    int ret = -1;
    if (inst) {
        mdnsd_service_t airplay;
        memset(&airplay, 0, sizeof(airplay));
        snprintf(airplay.type, sizeof(airplay.type), "_airplay._tcp.local");
        snprintf(airplay.name, sizeof(airplay.name), "%s._airplay._tcp.local", name);
        airplay.port = (unsigned short)airplayPort;
        airplay.registered = 1;
        mdnsd_txt_add(&airplay.txt, "deviceid", deviceId);
        mdnsd_txt_add(&airplay.txt, "features", "0x5A7FFEE6,0x0");
        mdnsd_txt_add(&airplay.txt, "pw", "false");
        mdnsd_txt_add(&airplay.txt, "flags", "0x4");
        mdnsd_txt_add(&airplay.txt, "model", "AppleTV3,2");
        mdnsd_txt_add(&airplay.txt, "pk", pkHex);
        mdnsd_txt_add(&airplay.txt, "pi", "2e388006-13ba-4041-9a67-25dd4a43d536");
        mdnsd_txt_add(&airplay.txt, "srcvers", "220.68");
        mdnsd_txt_add(&airplay.txt, "vv", "2");

        mdnsd_service_t raop;
        memset(&raop, 0, sizeof(raop));
        snprintf(raop.type, sizeof(raop.type), "_raop._tcp.local");
        snprintf(raop.name, sizeof(raop.name), "%s@%s._raop._tcp.local", hwHex, name);
        raop.port = (unsigned short)raopPort;
        raop.registered = 1;
        mdnsd_txt_add(&raop.txt, "ch", "2");
        mdnsd_txt_add(&raop.txt, "cn", "0,1,2,3");
        mdnsd_txt_add(&raop.txt, "da", "true");
        mdnsd_txt_add(&raop.txt, "et", "0,3,5");
        mdnsd_txt_add(&raop.txt, "vv", "2");
        mdnsd_txt_add(&raop.txt, "ft", "0x5A7FFEE6,0x0");
        mdnsd_txt_add(&raop.txt, "am", "AppleTV3,2");
        mdnsd_txt_add(&raop.txt, "md", "0,1,2");
        mdnsd_txt_add(&raop.txt, "rhd", "5.6.0.0");
        mdnsd_txt_add(&raop.txt, "pw", "false");
        mdnsd_txt_add(&raop.txt, "sr", "44100");
        mdnsd_txt_add(&raop.txt, "ss", "16");
        mdnsd_txt_add(&raop.txt, "sv", "false");
        mdnsd_txt_add(&raop.txt, "tp", "UDP");
        mdnsd_txt_add(&raop.txt, "txtvers", "1");
        mdnsd_txt_add(&raop.txt, "sf", "0x4");
        mdnsd_txt_add(&raop.txt, "vs", "220.68");
        mdnsd_txt_add(&raop.txt, "vn", "65537");
        mdnsd_txt_add(&raop.txt, "pk", pkHex);

        mdnsd_set_services(inst, &airplay, &raop);
        ret = mdnsd_start(inst);
        if (ret == 0) {
            g_mdnsd = inst;
            mdnsd_announce(inst, MDNSD_TTL_SERVICE);
        } else {
            mdnsd_destroy(inst);
        }
    }
    pthread_mutex_unlock(&g_mdnsd_lock);

    (*env)->ReleaseStringUTFChars(env, nameStr, name);
    (*env)->ReleaseStringUTFChars(env, hwHexStr, hwHex);
    (*env)->ReleaseStringUTFChars(env, deviceIdColonStr, deviceId);
    (*env)->ReleaseStringUTFChars(env, pkHexStr, pkHex);
    return ret;
}

JNIEXPORT void JNICALL
Java_io_kafetv_AirPlayCrypto_mdnsAnnounce(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pthread_mutex_lock(&g_mdnsd_lock);
    if (g_mdnsd) {
        mdnsd_announce(g_mdnsd, MDNSD_TTL_SERVICE);
    }
    pthread_mutex_unlock(&g_mdnsd_lock);
}

JNIEXPORT void JNICALL
Java_io_kafetv_AirPlayCrypto_mdnsStop(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pthread_mutex_lock(&g_mdnsd_lock);
    mdnsd_t *old = g_mdnsd;
    g_mdnsd = NULL;
    if (old) {
        mdnsd_announce(old, 0);
        mdnsd_destroy(old);
    }
    pthread_mutex_unlock(&g_mdnsd_lock);
}

JNIEXPORT jbyteArray JNICALL
Java_io_kafetv_AirPlayCrypto_fpSetup(JNIEnv *env, jclass cls, jbyteArray reqArr) {
    (void)cls;
    if (!reqArr) return NULL;
    jsize len = (*env)->GetArrayLength(env, reqArr);
    jbyte *req = (*env)->GetByteArrayElements(env, reqArr, NULL);
    if (!req) return NULL;

    jbyteArray out = NULL;
    if (len == 16 && (uint8_t)req[4] == 0x03) {
        int mode = ((uint8_t)req[14]) & 0x03;
        out = (*env)->NewByteArray(env, 142);
        if (out) {
            (*env)->SetByteArrayRegion(env, out, 0, 142, (const jbyte *)reply_message[mode]);
        }
    } else if (len == 164 && (uint8_t)req[4] == 0x03) {
        uint8_t res[32];
        memcpy(res, fp_header, 12);
        memcpy(res + 12, req + 144, 20);
        out = (*env)->NewByteArray(env, 32);
        if (out) {
            (*env)->SetByteArrayRegion(env, out, 0, 32, (const jbyte *)res);
        }
    }

    (*env)->ReleaseByteArrayElements(env, reqArr, req, JNI_ABORT);
    return out;
}

JNIEXPORT jbyteArray JNICALL
Java_io_kafetv_AirPlayCrypto_fpDecrypt(JNIEnv *env, jclass cls, jbyteArray msg3Arr, jbyteArray ekeyArr) {
    (void)cls;
    if (!msg3Arr || !ekeyArr) return NULL;
    if ((*env)->GetArrayLength(env, msg3Arr) < 164 || (*env)->GetArrayLength(env, ekeyArr) < 72) return NULL;

    uint8_t msg3[164];
    uint8_t ekey[72];
    uint8_t aeskey[16];
    (*env)->GetByteArrayRegion(env, msg3Arr, 0, 164, (jbyte *)msg3);
    (*env)->GetByteArrayRegion(env, ekeyArr, 0, 72, (jbyte *)ekey);

    playfair_decrypt(msg3, ekey, aeskey);

    jbyteArray out = (*env)->NewByteArray(env, 16);
    if (out) {
        (*env)->SetByteArrayRegion(env, out, 0, 16, (const jbyte *)aeskey);
    }
    return out;
}

JNIEXPORT void JNICALL
Java_io_kafetv_AirPlayCrypto_ed25519Keypair(JNIEnv *env, jclass cls, jbyteArray seedArr, jbyteArray pubArr, jbyteArray privArr) {
    (void)cls;
    if (!seedArr || !pubArr || !privArr) return;
    if ((*env)->GetArrayLength(env, seedArr) < 32 || (*env)->GetArrayLength(env, pubArr) < 32
            || (*env)->GetArrayLength(env, privArr) < 64) return;
    uint8_t seed[32], pub[32], priv[64];
    (*env)->GetByteArrayRegion(env, seedArr, 0, 32, (jbyte *)seed);
    ed25519_create_keypair(pub, priv, seed);
    (*env)->SetByteArrayRegion(env, pubArr, 0, 32, (const jbyte *)pub);
    (*env)->SetByteArrayRegion(env, privArr, 0, 64, (const jbyte *)priv);
}

JNIEXPORT jbyteArray JNICALL
Java_io_kafetv_AirPlayCrypto_ed25519Sign(JNIEnv *env, jclass cls, jbyteArray msgArr, jbyteArray pubArr, jbyteArray privArr) {
    (void)cls;
    if (!msgArr || !pubArr || !privArr) return NULL;
    if ((*env)->GetArrayLength(env, pubArr) < 32 || (*env)->GetArrayLength(env, privArr) < 64) return NULL;
    jsize msgLen = (*env)->GetArrayLength(env, msgArr);
    jbyte *msg = (*env)->GetByteArrayElements(env, msgArr, NULL);
    if (!msg) return NULL;
    uint8_t pub[32], priv[64], sig[64];
    (*env)->GetByteArrayRegion(env, pubArr, 0, 32, (jbyte *)pub);
    (*env)->GetByteArrayRegion(env, privArr, 0, 64, (jbyte *)priv);

    ed25519_sign(sig, (const unsigned char *)msg, (size_t)msgLen, pub, priv);
    (*env)->ReleaseByteArrayElements(env, msgArr, msg, JNI_ABORT);

    jbyteArray out = (*env)->NewByteArray(env, 64);
    if (out) {
        (*env)->SetByteArrayRegion(env, out, 0, 64, (const jbyte *)sig);
    }
    return out;
}

JNIEXPORT jboolean JNICALL
Java_io_kafetv_AirPlayCrypto_ed25519Verify(JNIEnv *env, jclass cls, jbyteArray sigArr, jbyteArray msgArr, jbyteArray pubArr) {
    (void)cls;
    if (!sigArr || !msgArr || !pubArr) return JNI_FALSE;
    if ((*env)->GetArrayLength(env, sigArr) < 64 || (*env)->GetArrayLength(env, pubArr) < 32) return JNI_FALSE;
    jsize msgLen = (*env)->GetArrayLength(env, msgArr);
    jbyte *msg = (*env)->GetByteArrayElements(env, msgArr, NULL);
    if (!msg) return JNI_FALSE;
    uint8_t sig[64], pub[32];
    (*env)->GetByteArrayRegion(env, sigArr, 0, 64, (jbyte *)sig);
    (*env)->GetByteArrayRegion(env, pubArr, 0, 32, (jbyte *)pub);

    int ok = ed25519_verify(sig, (const unsigned char *)msg, (size_t)msgLen, pub);
    (*env)->ReleaseByteArrayElements(env, msgArr, msg, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_io_kafetv_AirPlayCrypto_x25519(JNIEnv *env, jclass cls, jbyteArray secretArr, jbyteArray baseArr) {
    (void)cls;
    if (!secretArr || (*env)->GetArrayLength(env, secretArr) < 32) return NULL;
    if (baseArr && (*env)->GetArrayLength(env, baseArr) < 32) return NULL;
    uint8_t secret[32], base[32], outBuf[32];
    (*env)->GetByteArrayRegion(env, secretArr, 0, 32, (jbyte *)secret);
    if (baseArr) {
        (*env)->GetByteArrayRegion(env, baseArr, 0, 32, (jbyte *)base);
    } else {
        memset(base, 0, 32);
        base[0] = 9;
    }
    curve25519_donna(outBuf, secret, base);
    jbyteArray out = (*env)->NewByteArray(env, 32);
    if (out) {
        (*env)->SetByteArrayRegion(env, out, 0, 32, (const jbyte *)outBuf);
    }
    return out;
}
