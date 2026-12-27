/*
 * Etterlikna ncrypt.dll til test utan TPM. Berre til testar. Nøklane ligg ope i minnet.
 * Kompilert mot dei ekte Windows-hovudfilene, så storleik og plassering av felt blir kontrollert.
 *
 * x86_64-w64-mingw32-gcc -shared -O2 -Wall -o ncrypt_fake.dll ncrypt_fake.c -lbcrypt
 */
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <bcrypt.h>
#include <ncrypt.h>
#include <string.h>
#include <wchar.h>

#define API __declspec(dllexport) SECURITY_STATUS WINAPI
enum { PROVIDER = 0x50, KEY, PUBLIC, SECRET };
typedef struct {
    int kind, final, policy_set;
    wchar_t name[128];
    BCRYPT_KEY_HANDLE key;
    BCRYPT_SECRET_HANDLE secret;
} object;

static object *stored[64];
static BCRYPT_ALG_HANDLE ecdh, sha;

static object *new_object(int kind) {
    object *o = calloc(1, sizeof *o);
    o->kind = kind;
    return o;
}
static object *as(ULONG_PTR h, int kind) {
    object *o = (object *)h;
    return o && o->kind == kind ? o : NULL;
}
static int find(const wchar_t *name) {
    for (int i = 0; i < 64; i++) if (stored[i] && !wcscmp(stored[i]->name, name)) return i;
    return -1;
}

API NCryptOpenStorageProvider(NCRYPT_PROV_HANDLE *out, LPCWSTR name, DWORD flags) {
    if (wcscmp(name, L"Microsoft Platform Crypto Provider") || flags) return NTE_INVALID_PARAMETER;
    if (!ecdh && BCryptOpenAlgorithmProvider(&ecdh, BCRYPT_ECDH_P256_ALGORITHM, NULL, 0)) return NTE_FAIL;
    if (!sha && BCryptOpenAlgorithmProvider(&sha, BCRYPT_SHA256_ALGORITHM, NULL, 0)) return NTE_FAIL;
    *out = (NCRYPT_PROV_HANDLE)new_object(PROVIDER);
    return 0;
}
API NCryptCreatePersistedKey(NCRYPT_PROV_HANDLE p, NCRYPT_KEY_HANDLE *out, LPCWSTR alg, LPCWSTR name, DWORD spec, DWORD flags) {
    if (!as(p, PROVIDER)) return NTE_INVALID_HANDLE;
    if (wcscmp(alg, L"ECDH_P256") || spec || flags) return NTE_INVALID_PARAMETER;
    if (find(name) >= 0) return NTE_EXISTS;
    object *o = new_object(KEY);
    wcsncpy(o->name, name, 127);
    if (BCryptGenerateKeyPair(ecdh, &o->key, 256, 0)) return NTE_FAIL;
    *out = (NCRYPT_KEY_HANDLE)o;
    return 0;
}
API NCryptSetProperty(NCRYPT_HANDLE h, LPCWSTR prop, PBYTE data, DWORD size, DWORD flags) {
    object *o = as(h, KEY);
    if (!o) return NTE_INVALID_HANDLE;
    if (wcscmp(prop, NCRYPT_EXPORT_POLICY_PROPERTY) || size != 4 || *(DWORD *)data != 0) return NTE_INVALID_PARAMETER;
    o->policy_set = 1;
    return 0;
}
API NCryptGetProperty(NCRYPT_HANDLE h, LPCWSTR prop, PBYTE out, DWORD size, DWORD *result, DWORD flags) {
    static const wchar_t type[] = L"TPM-Version:2.0 -Level:0-Revision:1.38-VendorID:'FAKE'";
    if (!as(h, PROVIDER) || wcscmp(prop, NCRYPT_PCP_PLATFORM_TYPE_PROPERTY) || size < sizeof type) return NTE_NOT_SUPPORTED;
    memcpy(out, type, sizeof type);
    *result = sizeof type;
    return 0;
}
API NCryptFinalizeKey(NCRYPT_KEY_HANDLE h, DWORD flags) {
    object *o = as(h, KEY);
    if (!o) return NTE_INVALID_HANDLE;
    if (!o->policy_set) return NTE_INVALID_PARAMETER;
    if (BCryptFinalizeKeyPair(o->key, 0)) return NTE_FAIL;
    o->final = 1;
    for (int i = 0; i < 64; i++) if (!stored[i]) { stored[i] = o; return 0; }
    return NTE_NO_MEMORY;
}
API NCryptOpenKey(NCRYPT_PROV_HANDLE p, NCRYPT_KEY_HANDLE *out, LPCWSTR name, DWORD spec, DWORD flags) {
    if (!as(p, PROVIDER)) return NTE_INVALID_HANDLE;
    int i = find(name);
    if (i < 0) return NTE_BAD_KEYSET;
    *out = (NCRYPT_KEY_HANDLE)stored[i];
    return 0;
}
API NCryptExportKey(NCRYPT_KEY_HANDLE h, NCRYPT_KEY_HANDLE e, LPCWSTR type, NCryptBufferDesc *d, PBYTE out, DWORD size, DWORD *result, DWORD flags) {
    object *o = as(h, KEY);
    if (!o || !o->final) return NTE_INVALID_HANDLE;
    if (wcscmp(type, BCRYPT_ECCPUBLIC_BLOB)) return NTE_NOT_SUPPORTED;
    return BCryptExportKey(o->key, NULL, type, out, size, result, 0) ? NTE_FAIL : 0;
}
API NCryptImportKey(NCRYPT_PROV_HANDLE p, NCRYPT_KEY_HANDLE i, LPCWSTR type, NCryptBufferDesc *d, NCRYPT_KEY_HANDLE *out, PBYTE data, DWORD size, DWORD flags) {
    if (!as(p, PROVIDER)) return NTE_INVALID_HANDLE;
    object *o = new_object(PUBLIC);
    if (BCryptImportKeyPair(ecdh, NULL, type, &o->key, data, size, 0)) return NTE_BAD_DATA;
    *out = (NCRYPT_KEY_HANDLE)o;
    return 0;
}
API NCryptSecretAgreement(NCRYPT_KEY_HANDLE priv, NCRYPT_KEY_HANDLE pub, NCRYPT_SECRET_HANDLE *out, DWORD flags) {
    object *a = as(priv, KEY), *b = as(pub, PUBLIC);
    if (!a || !b) return NTE_INVALID_HANDLE;
    object *o = new_object(SECRET);
    if (BCryptSecretAgreement(a->key, b->key, &o->secret, 0)) return NTE_FAIL;
    *out = (NCRYPT_SECRET_HANDLE)o;
    return 0;
}
/* Same rekkjefølgje som Microsoft skildrar: alle prepend, så hemmelegheita, så alle append. */
API NCryptDeriveKey(NCRYPT_SECRET_HANDLE h, LPCWSTR kdf, NCryptBufferDesc *d, PBYTE out, DWORD size, DWORD *result, ULONG flags) {
    object *o = as(h, SECRET);
    if (!o) return NTE_INVALID_HANDLE;
    if (wcscmp(kdf, BCRYPT_KDF_HASH) || !d || d->ulVersion || size < 32) return NTE_INVALID_PARAMETER;
    BYTE z[32], be[32];
    DWORD n = 0;
    if (BCryptDeriveKey(o->secret, L"TRUNCATE", NULL, z, 32, &n, 0) || n != 32) return NTE_FAIL;
    for (int i = 0; i < 32; i++) be[i] = z[31 - i];
    BCRYPT_HASH_HANDLE hash;
    if (BCryptCreateHash(sha, &hash, NULL, 0, NULL, 0, 0)) return NTE_FAIL;
    int algorithm = 0;
    for (ULONG i = 0; i < d->cBuffers; i++) {
        BCryptBuffer *b = &d->pBuffers[i];
        if (b->BufferType == KDF_HASH_ALGORITHM) {
            if (b->cbBuffer != sizeof L"SHA256" || memcmp(b->pvBuffer, L"SHA256", b->cbBuffer)) return NTE_BAD_ALGID;
            algorithm = 1;
        }
        if (b->BufferType == KDF_SECRET_PREPEND) BCryptHashData(hash, b->pvBuffer, b->cbBuffer, 0);
    }
    if (!algorithm) return NTE_BAD_ALGID;
    BCryptHashData(hash, be, 32, 0);
    for (ULONG i = 0; i < d->cBuffers; i++)
        if (d->pBuffers[i].BufferType == KDF_SECRET_APPEND) BCryptHashData(hash, d->pBuffers[i].pvBuffer, d->pBuffers[i].cbBuffer, 0);
    BCryptFinishHash(hash, out, 32, 0);
    BCryptDestroyHash(hash);
    *result = 32;
    return 0;
}
API NCryptDeleteKey(NCRYPT_KEY_HANDLE h, DWORD flags) {
    object *o = as(h, KEY);
    if (!o) return NTE_INVALID_HANDLE;
    int i = find(o->name);
    if (i >= 0) stored[i] = NULL;
    return 0;
}
API NCryptFreeObject(NCRYPT_HANDLE h) {
    object *o = (object *)h;
    if (!o || o->kind < PROVIDER || o->kind > SECRET) return NTE_INVALID_HANDLE;
    if (o->kind == PUBLIC) BCryptDestroyKey(o->key);
    if (o->kind == SECRET) BCryptDestroySecret(o->secret);
    if (o->kind != KEY) { o->kind = 0; free(o); }
    return 0;
}
