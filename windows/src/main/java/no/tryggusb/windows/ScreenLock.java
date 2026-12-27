package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

/**
 * Seier om skjermen er låst. Når Windows viser låseskjermen, er eit anna skrivebord aktivt,
 * og eit vanleg program får ikkje opna det. Det same gjeld dei sekunda ein UAC-dialog er oppe.
 */
final class ScreenLock {

    private static final int DESKTOP_READOBJECTS = 1;

    private final MethodHandle openInputDesktop;
    private final MethodHandle closeDesktop;

    ScreenLock() {
        SymbolLookup lib = Native.systemLibrary("user32.dll");
        openInputDesktop = Native.function(lib, "OpenInputDesktop", FunctionDescriptor.of(LONG, INT, INT, INT));
        closeDesktop = Native.function(lib, "CloseDesktop", FunctionDescriptor.of(INT, LONG));
    }

    boolean isUnlocked() {
        try {
            long desktop = (long) openInputDesktop.invokeExact(0, 0, DESKTOP_READOBJECTS);
            if (desktop == 0) {
                return false;
            }
            int ignored = (int) closeDesktop.invokeExact(desktop);
            return true;
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }
}
