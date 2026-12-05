package com.lunarboreal.core.web;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConsoleCaptureTest {
    @Test void oversizedMessagesAreBoundedInBothHistoryAndBroadcast() throws Exception {
        var sent = new ArrayList<Map<String, Object>>();
        var capture = new ConsoleCapture(sent::add);
        accept(capture, "a".repeat(2 * 1024 * 1024), null);

        String message = (String) capture.history().getFirst().get("message");
        assertEquals(8192, message.length());
        assertTrue(message.endsWith("... [truncated]"));
        assertSame(capture.history().getFirst(), sent.getFirst());
    }

    @Test void secretsAreRedactedBeforeTruncatingAtTheBoundary() throws Exception {
        var capture = new ConsoleCapture(line -> {});
        capture.addSecret("private-test-secret");
        accept(capture, "a".repeat(8172) + "private-test-secret" + "b".repeat(100), null);

        String message = (String) capture.history().getFirst().get("message");
        assertFalse(message.contains("private"));
        assertTrue(message.contains("*****"));
        assertTrue(message.endsWith("... [truncated]"));
    }

    @Test void pluginColorsAndBoundedExceptionDetailsRemainAvailable() throws Exception {
        var sent = new ArrayList<Map<String, Object>>();
        var capture = new ConsoleCapture(sent::add);
        String colored = "\u001b[38:2::3:4:5mANSI\u001b[0m \u00a7clegacy\u00a7r &#aabbccRGB&r";
        accept(capture, colored + "\u001b[2J", new IllegalStateException("failure"));

        String message = (String) capture.history().getFirst().get("message");
        assertTrue(message.startsWith(colored + "\njava.lang.IllegalStateException: failure"));
        assertTrue(message.contains("\n\tat "));
        assertFalse(message.contains("\u001b[2J"));
        assertEquals(message, sent.getFirst().get("message"));
    }

    @Test void secretsSplitByColorCodesAreRedactedInExistingAndLiveEntries() throws Exception {
        var sent = new ArrayList<Map<String, Object>>();
        var capture = new ConsoleCapture(sent::add);
        String message = "password: private\u00a7c-test\u001b[31m-&asecret";
        accept(capture, message, null);
        capture.addSecret("private-test-secret");
        accept(capture, message, null);
        accept(capture, "password: \u00a7cprivate-test-secret\u00a7r", null);

        assertEquals("password: ******", capture.history().getFirst().get("message"));
        assertEquals("password: ******", sent.get(1).get("message"));
        assertEquals("password: \u00a7c******\u00a7r", sent.get(2).get("message"));
    }

    @Test void truncationKeepsSupplementaryCharactersIntact() throws Exception {
        var capture = new ConsoleCapture(line -> {});
        String prefix = "a".repeat(8176);
        accept(capture, prefix + "\ud83d\ude00" + "b".repeat(100), null);

        assertEquals(prefix + "... [truncated]", capture.history().getFirst().get("message"));
    }

    @Test void truncationKeepsColorCodesIntact() throws Exception {
        var capture = new ConsoleCapture(line -> {});
        String prefix = "a".repeat(8176);
        accept(capture, prefix + "\u001b[31m" + "b".repeat(100), null);

        assertEquals(prefix + "... [truncated]", capture.history().getFirst().get("message"));
    }

    private static void accept(ConsoleCapture capture, String message, Throwable thrown) throws Exception {
        LogEvent event = Log4jLogEvent.newBuilder()
                .setLoggerName("test.console")
                .setLevel(Level.INFO)
                .setTimeMillis(1)
                .setThreadName("test")
                .setMessage(new SimpleMessage(message))
                .setThrown(thrown)
                .build();
        Method accept = ConsoleCapture.class.getDeclaredMethod("accept", LogEvent.class);
        accept.setAccessible(true);
        accept.invoke(capture, event);
    }
}
