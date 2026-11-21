package com.ransomguard.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Reads one UTF-8, newline-delimited message without allowing unbounded allocation. */
final class BoundedLineReader {
    String readLine(InputStream input, int maximumBytes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.min(maximumBytes, 8_192));
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') {
                return decode(bytes.toByteArray());
            }
            if (bytes.size() >= maximumBytes) {
                throw new MessageTooLargeException(maximumBytes);
            }
            bytes.write(value);
        }
        if (bytes.size() == 0) {
            return null;
        }
        return decode(bytes.toByteArray());
    }

    private String decode(byte[] bytes) throws IOException {
        int length = bytes.length;
        if (length > 0 && bytes[length - 1] == '\r') {
            length--;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, length))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException("Message is not valid UTF-8", exception);
        }
    }

    static final class MessageTooLargeException extends IOException {
        MessageTooLargeException(int maximumBytes) {
            super("Message exceeds the maximum size of " + maximumBytes + " bytes");
        }
    }
}
