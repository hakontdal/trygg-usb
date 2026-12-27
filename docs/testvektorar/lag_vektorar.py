#!/usr/bin/env python3
"""Lagar og kontrollerer testvektorar for TryggUSB-tilgangsfila, format 1.

Treng: pip install cryptography jwcrypto
Bruk:  python3 lag_vektorar.py UTFIL
Alle nøklar er offentlege testnøklar. Bruk dei aldri til ekte data.
Vektorane er faste: same køyring gir same fil.
"""
import base64, hashlib, hmac, json, pathlib, sys
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.keywrap import aes_key_wrap
from jwcrypto import jwe, jwk

ALG = b"ECDH-ES+A256KW"
LIST = (pathlib.Path(__file__).resolve().parent.parent / "ordliste/ordliste-nn.txt").read_bytes()
assert hashlib.sha256(LIST).hexdigest() == "38956a01f54431d2de11a8a82b423ff206098c27678b8dcb8264ddc88de2a5f4"
WORDS = LIST.decode("utf-8").splitlines()
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551


def b64(b): return base64.urlsafe_b64encode(b).rstrip(b"=").decode()
def u32(n): return n.to_bytes(4, "big")
def det(label, n=32): return hashlib.shake_256(b"TryggUSB test " + label.encode()).digest(n)


OTHER = u32(len(ALG)) + ALG + u32(0) + u32(0) + u32(256)


def key(label):
    return ec.derive_private_key(int.from_bytes(det(label), "big") % (N - 1) + 1, ec.SECP256R1())


def jwk_pub(k):
    n = k.public_key().public_numbers()
    return {"kty": "EC", "crv": "P-256", "x": b64(n.x.to_bytes(32, "big")), "y": b64(n.y.to_bytes(32, "big"))}


def priv(k): return k.private_numbers().private_value.to_bytes(32, "big")


def kek(z): return hashlib.sha256(u32(1) + z + OTHER).digest()


def to_words(entropy):
    """11 bit per ord. Dei siste 8 bitane er første byte av SHA-256."""
    n = int.from_bytes(entropy + hashlib.sha256(entropy).digest()[:1], "big")
    return [WORDS[(n >> (253 - 11 * i)) & 2047] for i in range(24)]


def from_words(words):
    n = 0
    for w in words:
        n = n << 11 | WORDS.index(w)
    data = n.to_bytes(33, "big")
    assert hashlib.sha256(data[:32]).digest()[:1] == data[32:]
    return data[:32]


def recipient(kid, k, eph, cek):
    z = eph.exchange(ec.ECDH(), k.public_key())
    w = kek(z)
    return ({"header": {"alg": ALG.decode(), "kid": kid, "epk": jwk_pub(eph)}, "encrypted_key": b64(aes_key_wrap(w, cek))},
            {"kid": kid, "privateKey": priv(k).hex(), "epkPrivate": priv(eph).hex(), "z": z.hex(), "kek": w.hex()})


def key_id(mk): return hmac.new(mk, b"TryggUSB keyId v1", hashlib.sha256).digest()


def eph_leading_zero(k):
    i = 0
    while True:
        e = key(f"epk-null-{i}")
        if e.exchange(ec.ECDH(), k.public_key())[0] == 0:
            return e
        i += 1


def build():
    mk, m, r = det("masterkey", 64), key("maskin"), key("gjenoppretting")
    mkid, rkid = "m." + b64(det("kid-m", 16)), "r." + b64(det("kid-r", 16))
    kid = key_id(mk)
    when = "2026-12-27T15:30:00Z"
    payload = {
        "v": 1, "stickId": b64(det("stick", 16)), "gen": 1,
        "current": {"dir": "vault-" + det("dir", 8).hex(), "masterkey": b64(mk), "keyId": b64(kid)},
        "next": None, "trash": [],
        "recipients": [
            {"kid": mkid, "type": "machine", "name": "Testmaskin", "platform": "macos", "addedAt": when, "jwk": jwk_pub(m)},
            {"kid": rkid, "type": "recovery", "name": "Gjenoppretting", "platform": None, "addedAt": when, "jwk": jwk_pub(r)},
        ]}
    prot = b64(json.dumps({"enc": "A256GCM", "cty": "json", "crit": ["tryggusb.v"], "tryggusb.v": 1}, separators=(",", ":")).encode())
    cek, iv = det("cek"), det("iv", 12)
    # Maskinmottakaren brukar ein epk som gir Z med leiande null.
    r1, t1 = recipient(mkid, m, eph_leading_zero(m), cek)
    r2, t2 = recipient(rkid, r, key("epk-r"), cek)
    clear = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode()
    ct = AESGCM(cek).encrypt(iv, clear, prot.encode())
    access = {"protected": prot, "recipients": [r1, r2], "iv": b64(iv), "ciphertext": b64(ct[:-16]), "tag": b64(ct[-16:])}
    bits = int.from_bytes(kid, "big") >> (256 - 66)
    code = [WORDS[(bits >> (55 - 11 * i)) & 2047] for i in range(6)]
    return {
        "note": "Offentlege testnoklar. Bruk dei aldri til ekte data.",
        "otherInfo": OTHER.hex(), "cek": cek.hex(), "recipients": [t1, t2],
        "recoveryWords": " ".join(to_words(priv(r))), "keyId": kid.hex(), "keyIdWords": " ".join(code),
        "payload": payload, "accessFile": access}


def verify(v):
    """Opnar fila med eit uavhengig JWE-bibliotek (jwcrypto)."""
    names = {"tryggusb.v": jwe.JWEHeaderRegistry["alg"].__class__("TryggUSB-format", False, True, None)}
    for t, rec in zip(v["recipients"], v["payload"]["recipients"]):
        tok = jwe.JWE(header_registry=names)
        tok.deserialize(json.dumps(v["accessFile"]))
        k = jwk.JWK(**rec["jwk"], d=b64(bytes.fromhex(t["privateKey"])))
        tok.decrypt(k)
        assert json.loads(tok.payload) == v["payload"]
    assert v["recipients"][0]["z"].startswith("00")
    assert from_words(v["recoveryWords"].split()).hex() == v["recipients"][1]["privateKey"]


if __name__ == "__main__":
    vec = build()
    verify(vec)
    with open(sys.argv[1], "w", encoding="utf-8") as f:
        json.dump(vec, f, indent=2, ensure_ascii=False)
        f.write("\n")
    print("OK: opna med jwcrypto for begge mottakarane")
