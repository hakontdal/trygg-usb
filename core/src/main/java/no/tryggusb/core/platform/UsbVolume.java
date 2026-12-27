// SPDX-License-Identifier: AGPL-3.0-or-later
package no.tryggusb.core.platform;

import java.nio.file.Path;

/**
 * Eit volum på ei USB-eining.
 *
 * @param id    stabil frå tilkopling til fråkopling, til dømes volum-GUID eller BSD-namn
 * @param root  rota på volumet, til dømes E:\ eller /Volumes/MINNE
 * @param label volumnamnet, tom tekst når det manglar
 */
public record UsbVolume(String id, Path root, String label) {
}
