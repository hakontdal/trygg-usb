// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.nio.file.Path;

/**
 * @param root       rota i det opne filsystemet. Kjernen eig og lukkar det, ikkje plattforma
 * @param volumeName namnet brukaren skal sjå på disken
 * @param volumeId   stabil ID for eininga, trygg å bruka i filnamn
 * @param readOnly   monter berre for lesing
 */
public record MountRequest(Path root, String volumeName, String volumeId, boolean readOnly) {
}
