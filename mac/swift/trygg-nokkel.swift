// trygg-nokkel: nøkkelhjelparen til TryggUSB på Mac.
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Følgjer protokoll A i docs/grensesnitt.md: éi JSON-linje inn på stdin gir
// éi JSON-linje ut på stdout. Programmet avsluttar når stdin blir lukka.
//
// Den private nøkkelen blir laga i Secure Enclave og kan ikkje lesast ut.
// keyRef er base64 av dataRepresentation, ein kryptert referanse som berre
// verkar på Mac-en der han vart laga. Han er ikkje bunden til dette programmet:
// eit anna program på same brukarkonto kan bruka han. Sjå mac/README.md.
//
// Rå Z (den delte hemmelegheita) forlèt aldri dette programmet.

import CryptoKit
import Foundation
import Security

struct HelperError: Error {
    let code: String
    let message: String
}

let maxLine = 64 * 1024

func field(_ request: [String: Any], _ name: String) throws -> String {
    guard let value = request[name] as? String, !value.isEmpty else {
        throw HelperError(code: "bad_request", message: "Feltet \(name) manglar")
    }
    return value
}

func bytes(_ request: [String: Any], _ name: String) throws -> Data {
    // Tom tekst er lov her: prepend og append kan vera tomme.
    guard let text = request[name] as? String, let data = Data(base64Encoded: text) else {
        throw HelperError(code: "bad_request", message: "Feltet \(name) er ikkje gyldig base64")
    }
    return data
}

func requireEnclave() throws {
    guard SecureEnclave.isAvailable else {
        throw HelperError(code: "unavailable", message: "Secure Enclave er ikkje tilgjengeleg på denne maskina")
    }
}

func createKey() throws -> SecureEnclave.P256.KeyAgreement.PrivateKey {
    try requireEnclave()
    var cfError: Unmanaged<CFError>?
    guard let access = SecAccessControlCreateWithFlags(
        kCFAllocatorDefault,
        kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        .privateKeyUsage,
        &cfError
    ) else {
        cfError?.release()
        throw HelperError(code: "internal", message: "Fekk ikkje laga tilgangsregel for nøkkelen")
    }
    return try SecureEnclave.P256.KeyAgreement.PrivateKey(accessControl: access)
}

func loadKey(_ keyRef: String) throws -> SecureEnclave.P256.KeyAgreement.PrivateKey {
    guard let blob = Data(base64Encoded: keyRef) else {
        throw HelperError(code: "bad_request", message: "keyRef er ikkje gyldig base64")
    }
    try requireEnclave()
    do {
        return try SecureEnclave.P256.KeyAgreement.PrivateKey(dataRepresentation: blob)
    } catch {
        throw HelperError(code: "key_lost", message: "Nøkkelen høyrer ikkje til denne maskina, eller han er øydelagd")
    }
}

/// SHA-256(prepend || Z || append)
func derive(_ secret: SharedSecret, prepend: Data, append: Data) -> Data {
    var hash = SHA256()
    hash.update(data: prepend)
    secret.withUnsafeBytes { hash.update(bufferPointer: $0) }
    hash.update(data: append)
    return Data(hash.finalize())
}

func handle(_ request: [String: Any]) throws -> [String: Any] {
    switch try field(request, "op") {
    case "info":
        return ["ok": true, "available": SecureEnclave.isAvailable, "backend": "secure-enclave"]

    case "create":
        _ = try field(request, "kid")
        let key = try createKey()
        return [
            "ok": true,
            "keyRef": key.dataRepresentation.base64EncodedString(),
            "publicKey": key.publicKey.x963Representation.base64EncodedString(),
        ]

    case "load":
        let key = try loadKey(try field(request, "keyRef"))
        return ["ok": true, "publicKey": key.publicKey.x963Representation.base64EncodedString()]

    case "derive":
        let peerBytes = try bytes(request, "peerPublicKey")
        let prepend = try bytes(request, "prepend")
        let append = try bytes(request, "append")
        // CryptoKit avviser punkt som ikkje ligg på kurva.
        guard peerBytes.count == 65,
              let peer = try? P256.KeyAgreement.PublicKey(x963Representation: peerBytes) else {
            throw HelperError(code: "bad_request", message: "peerPublicKey er ikkje ein gyldig P-256-nøkkel")
        }
        let key = try loadKey(try field(request, "keyRef"))
        let secret: SharedSecret
        do {
            secret = try key.sharedSecretFromKeyAgreement(with: peer)
        } catch {
            // Skjer til dømes når skjermen er låst.
            throw HelperError(code: "denied", message: "Secure Enclave nekta å bruka nøkkelen no")
        }
        return ["ok": true, "key": derive(secret, prepend: prepend, append: append).base64EncodedString()]

    case "delete":
        // Secure Enclave lagrar ikkje nøkkelen. Han er borte når keyRef er sletta, og det gjer kjernen.
        _ = try field(request, "keyRef")
        return ["ok": true]

    default:
        throw HelperError(code: "bad_request", message: "Ukjend op")
    }
}

func answer(_ line: String) -> [String: Any] {
    do {
        guard line.utf8.count <= maxLine,
              let object = try? JSONSerialization.jsonObject(with: Data(line.utf8)),
              let request = object as? [String: Any] else {
            throw HelperError(code: "bad_request", message: "Linja er ikkje gyldig JSON")
        }
        return try handle(request)
    } catch let error as HelperError {
        return ["ok": false, "error": error.code, "message": error.message]
    } catch {
        // Berre feiltype og kode, aldri innhald frå førespurnaden.
        let ns = error as NSError
        return ["ok": false, "error": "internal", "message": "Intern feil (\(ns.domain) \(ns.code))"]
    }
}

/// Køyr «trygg-nokkel --sjolvtest» for å prøva brikka utan resten av programmet. Lagrar ingenting.
func selfTest() -> Int32 {
    print("macOS: \(ProcessInfo.processInfo.operatingSystemVersionString)")
    do {
        let created = try createKey()
        print("OK: nøkkel laga i Secure Enclave")
        let loaded = try loadKey(created.dataRepresentation.base64EncodedString())
        print("OK: nøkkelen kan hentast fram att")
        let soft = P256.KeyAgreement.PrivateKey()
        let prepend = Data([0, 0, 0, 1])
        let append = Data("sjolvtest".utf8)
        let a = derive(try loaded.sharedSecretFromKeyAgreement(with: soft.publicKey), prepend: prepend, append: append)
        let b = derive(try soft.sharedSecretFromKeyAgreement(with: created.publicKey), prepend: prepend, append: append)
        guard a == b else {
            print("RESULTAT: FEILA. Dei to sidene fekk ulikt svar.")
            return 1
        }
        print("OK: Secure Enclave og programvare fekk same svar")
        print("RESULTAT: BESTÅTT")
        return 0
    } catch let error as HelperError {
        print("RESULTAT: FEILA. \(error.message)")
    } catch {
        print("RESULTAT: FEILA. \(error)")
    }
    return 1
}

if CommandLine.arguments.contains("--sjolvtest") {
    exit(selfTest())
}

while let line = readLine(strippingNewline: true) {
    if line.isEmpty { continue }
    let reply = answer(line)
    if let data = try? JSONSerialization.data(withJSONObject: reply, options: [.sortedKeys]) {
        FileHandle.standardOutput.write(data + Data([0x0A]))
    }
}
