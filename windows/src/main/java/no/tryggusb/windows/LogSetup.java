package no.tryggusb.windows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Loggfil i den lokale mappa til brukaren. Startprogrammet set klassen med java.util.logging.config.class.
 *
 * <p>Loggen skal ikkje ha nøklar, gjenopprettingsord eller filnamn. Feil frå filsystemet har ofte stien i
 * meldinga, så meldinga blir berre teken med frå våre eigne feil og frå monteringa. For resten står feiltype og stad.
 */
public final class LogSetup {

    private static final int MAX_BYTES = 500_000;

    /** Kalla av java.util.logging. */
    public LogSetup() throws IOException {
        Path directory = Files.createDirectories(new WindowsPlatform().stateDirectory());
        // % er spesialteikn i mønsteret til FileHandler.
        String pattern = directory.toString().replace("%", "%%") + "\\logg-%g.txt";
        FileHandler handler = new FileHandler(pattern, MAX_BYTES, 2, true);
        handler.setEncoding("UTF-8");
        handler.setLevel(Level.INFO);
        handler.setFormatter(new SafeFormatter());
        Logger root = Logger.getLogger("");
        root.setLevel(Level.INFO);
        root.addHandler(handler);
    }

    static final class SafeFormatter extends Formatter {
        @Override
        public String format(LogRecord entry) {
            StringBuilder text = new StringBuilder()
                    .append(entry.getInstant().truncatedTo(ChronoUnit.SECONDS)).append(' ')
                    .append(entry.getLevel().getName()).append(' ')
                    .append(entry.getLoggerName()).append(": ")
                    .append(formatMessage(entry)).append("\r\n");
            int depth = 0;
            for (Throwable t = entry.getThrown(); t != null && depth < 8; t = t.getCause(), depth++) {
                text.append("    ").append(t.getClass().getName());
                if (hasSafeMessage(t)) {
                    text.append(": ").append(t.getMessage());
                }
                text.append("\r\n");
                StackTraceElement[] stack = t.getStackTrace();
                for (int i = 0; i < Math.min(12, stack.length); i++) {
                    text.append("        ").append(stack[i]).append("\r\n");
                }
            }
            return text.toString();
        }

        private static boolean hasSafeMessage(Throwable t) {
            String name = t.getClass().getName();
            return name.startsWith("no.tryggusb.") || name.startsWith("org.cryptomator.integrations.mount.")
                    || name.startsWith("org.cryptomator.jfuse.") || t instanceof LinkageError;
        }
    }
}
