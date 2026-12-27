package no.tryggusb.windows;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import no.tryggusb.core.platform.UsbVolume;

/** Finn alle USB-volum som er tilkopla akkurat no. Nøkkelen i svaret er id-en til volumet. */
interface UsbScanner {

    Map<String, UsbVolume> scan();

    /** Den ekte utgåva, som spør Windows. */
    final class Windows implements UsbScanner {
        private final Volumes volumes;
        /** Busstypen endrar seg ikkje for eit volum, så han blir berre henta éin gong. */
        private Map<String, Boolean> usbByVolume = new HashMap<>();

        Windows(Volumes volumes) {
            this.volumes = volumes;
        }

        @Override
        public Map<String, UsbVolume> scan() {
            Map<String, UsbVolume> found = new HashMap<>();
            Map<String, Boolean> seen = new HashMap<>();
            int mask = volumes.driveMask();
            for (char letter = 'A'; letter <= 'Z'; letter++) {
                if ((mask & (1 << (letter - 'A'))) == 0) {
                    continue;
                }
                int type = volumes.driveType(letter);
                if (type != Volumes.DRIVE_REMOVABLE && type != Volumes.DRIVE_FIXED) {
                    continue;
                }
                Optional<String> guid = volumes.volumeGuid(letter);
                if (guid.isEmpty()) {
                    continue;
                }
                String key = letter + guid.get();
                Boolean usb = usbByVolume.get(key);
                if (usb == null) {
                    int bus = volumes.busType(letter);
                    usb = bus == Volumes.BUS_TYPE_USB;
                    if (bus == -1) {
                        // Ikkje noko svar enno. Prøv på nytt neste runde.
                        continue;
                    }
                }
                seen.put(key, usb);
                if (usb) {
                    Optional<String> label = volumes.label(letter);
                    if (label.isPresent()) {
                        found.put(guid.get(), new UsbVolume(guid.get(), Path.of(letter + ":\\"), label.get()));
                    }
                }
            }
            usbByVolume = seen;
            return found;
        }
    }
}
