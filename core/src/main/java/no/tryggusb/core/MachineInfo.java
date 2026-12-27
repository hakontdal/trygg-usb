// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core;

import java.time.Instant;

/**
 * Éin som kan opna eininga, slik brukaren ser det.
 *
 * @param kid         ID som blir brukt når maskina skal fjernast
 * @param recovery    sann for gjenopprettingsnøkkelen, som ikkje er ei maskin
 * @param platform    "windows", "macos" eller {@code null}
 * @param thisMachine sann for maskina programmet køyrer på
 */
public record MachineInfo(String kid, boolean recovery, String name, String platform, Instant addedAt, boolean thisMachine) {
}
