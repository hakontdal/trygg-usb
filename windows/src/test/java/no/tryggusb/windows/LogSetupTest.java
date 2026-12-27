package no.tryggusb.windows;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.NoSuchFileException;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Test;

import no.tryggusb.core.platform.MountException;

class LogSetupTest {

    @Test
    void fileNamesFromExceptionsAreLeftOut() {
        LogRecord entry = new LogRecord(Level.WARNING, "Montering feila");
        entry.setThrown(new MountException("WinFsp svara nei", new NoSuchFileException("T:\\hemmeleg.docx")));
        String text = new LogSetup.SafeFormatter().format(entry);
        assertTrue(text.contains("WinFsp svara nei"));
        assertTrue(text.contains("NoSuchFileException"));
        assertFalse(text.contains("hemmeleg"));
    }
}
