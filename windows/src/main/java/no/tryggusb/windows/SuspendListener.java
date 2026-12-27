package no.tryggusb.windows;

import static no.tryggusb.windows.Native.INT;
import static no.tryggusb.windows.Native.PTR;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Seier frå rett før maskina går i dvale, og når ho vaknar. Bruker PowerRegisterSuspendResumeNotification, som ikkje treng vindauge. */
final class SuspendListener {

    private static final Logger LOG = System.getLogger(SuspendListener.class.getName());
    private static final int DEVICE_NOTIFY_CALLBACK = 2;
    private static final int PBT_APMSUSPEND = 4;
    private static final int PBT_APMRESUMEAUTOMATIC = 18;

    private final Runnable beforeSleep;
    private final Runnable afterSleep;

    private SuspendListener(Runnable beforeSleep, Runnable afterSleep) {
        this.beforeSleep = beforeSleep;
        this.afterSleep = afterSleep;
    }

    /** Registreringa varer så lenge programmet køyrer. */
    static void register(Runnable beforeSleep, Runnable afterSleep) {
        SuspendListener self = new SuspendListener(beforeSleep, afterSleep);
        Arena arena = Arena.global();
        try {
            MethodHandle callback = MethodHandles.lookup().bind(self, "onPowerEvent",
                    MethodType.methodType(int.class, MemorySegment.class, int.class, MemorySegment.class));
            MemorySegment stub = Linker.nativeLinker().upcallStub(callback, FunctionDescriptor.of(INT, PTR, INT, PTR), arena);
            // DEVICE_NOTIFY_SUBSCRIBE_PARAMETERS { Callback; Context; }
            MemorySegment parameters = arena.allocate(16, 8);
            parameters.set(PTR, 0, stub);
            MemorySegment handle = arena.allocate(PTR);
            MethodHandle register = Native.function(Native.systemLibrary("powrprof.dll"),
                    "PowerRegisterSuspendResumeNotification", FunctionDescriptor.of(INT, INT, PTR, PTR));
            int status = (int) register.invokeExact(DEVICE_NOTIFY_CALLBACK, parameters, handle);
            if (status != 0) {
                throw new IllegalStateException("Windows svara med kode " + status);
            }
        } catch (Throwable t) {
            throw Native.unexpected(t);
        }
    }

    /** Kalla av Windows på ein eigen tråd. Eit unntak ut herifrå ville ha stoppa heile programmet. */
    @SuppressWarnings("unused")
    private int onPowerEvent(MemorySegment context, int type, MemorySegment setting) {
        try {
            if (type == PBT_APMSUSPEND) {
                beforeSleep.run();
            } else if (type == PBT_APMRESUMEAUTOMATIC) {
                afterSleep.run();
            }
        } catch (Throwable t) {
            LOG.log(Level.ERROR, "Handsaminga av dvale feila", t);
        }
        return 0;
    }
}
