/*
 * Copyright (C) 2011-2026 4th Line GmbH, Switzerland and others
 *
 * The contents of this file are subject to the terms of the
 * Common Development and Distribution License Version 1 or later
 * ("CDDL") (collectively, the "License"). You may not use this file
 * except in compliance with the License. See LICENSE.txt for more
 * information.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *
 * SPDX-License-Identifier: CDDL-1.0
 */
package org.jupnp.xml;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.xml.sax.InputSource;

/**
 * The input of a parser that cannot be configured to refuse a document type declaration, such as Android's. That parser
 * does not report the declaration before it is processed, so it has to be found in the input. Reading it fails with a
 * {@link DoctypeException}, and so does an XML declaration that not every parser ends at the same place.
 * <p>
 * Closing the source only closes the stream that was opened for its system identifier, not the streams of the given
 * source.
 */
final class DoctypeRejectingInputSource extends InputSource implements Closeable {

    private static final int MAX_XML_DECLARATION_LENGTH = 1024;

    private static final Pattern DECLARED_ENCODING = Pattern
            .compile("^(?:\u00EF\u00BB\u00BF)?<\\?xml\\s[^>]*?\\sencoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']");

    private InputStream openedStream;

    DoctypeRejectingInputSource(InputSource source) throws IOException {
        setPublicId(source.getPublicId());
        setSystemId(source.getSystemId());
        setEncoding(source.getEncoding());

        if (source.getCharacterStream() != null) {
            setCharacterStream(new PrologReader(source.getCharacterStream()));
        } else if (source.getByteStream() != null) {
            setCharacterStream(new PrologReader(decode(source.getByteStream(), source.getEncoding())));
        } else if (source.getSystemId() != null) {
            openedStream = open(source.getSystemId());
            try {
                setCharacterStream(new PrologReader(decode(openedStream, source.getEncoding())));
            } catch (IOException e) {
                close();
                throw e;
            }
        }
        // Without any input the parser reports the problem
    }

    @Override
    public void close() throws IOException {
        if (openedStream != null) {
            openedStream.close();
        }
    }

    private static InputStream open(String systemId) throws IOException {
        try {
            return new URL(systemId).openStream();
        } catch (MalformedURLException e) {
            // Android's parser also accepts the path of a file
            return new FileInputStream(systemId);
        }
    }

    /**
     * Decodes the stream here instead of in the parser, so that both see the same characters.
     */
    private static Reader decode(InputStream stream, String encoding) throws IOException {
        InputStream input = stream;
        String charset = encoding;
        if (charset == null) {
            input = new BufferedInputStream(stream);
            charset = detectEncoding(input);
        }
        PushbackReader reader = new PushbackReader(new InputStreamReader(input, charset));
        int first = reader.read();
        if (first != -1 && first != '\uFEFF') { // byte order mark
            reader.unread(first);
        }
        return reader;
    }

    /**
     * Detects the encoding of a document without external encoding information, see appendix F of the XML
     * specification.
     */
    private static String detectEncoding(InputStream stream) throws IOException {
        byte[] bytes = new byte[MAX_XML_DECLARATION_LENGTH];
        stream.mark(bytes.length);
        int length = 0;
        int count;
        while (length < bytes.length && (count = stream.read(bytes, length, bytes.length - length)) != -1) {
            length += count;
        }
        stream.reset();

        String start = new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
        if (start.startsWith("\u00FE\u00FF") || start.startsWith("\0<\0")) {
            return "UTF-16BE";
        }
        if (start.startsWith("\u00FF\u00FE") || start.startsWith("<\0")) {
            return "UTF-16LE";
        }
        Matcher matcher = DECLARED_ENCODING.matcher(start);
        return matcher.find() ? matcher.group(1) : "UTF-8";
    }

    static final class DoctypeException extends IOException {

        private static final long serialVersionUID = 1L;

        DoctypeException(String message) {
            super(message);
        }
    }

    /**
     * Checks everything in front of the root element, the only place where a document type declaration is allowed,
     * before the parser gets to see it.
     */
    private static final class PrologReader extends Reader {

        private enum State {
            /** Outside of markup */
            MISC,
            /** After <code>&lt;</code> */
            MARKUP,
            /** After <code>&lt;!</code> */
            DECLARATION,
            /** After <code>&lt;!-</code> */
            COMMENT_START,
            COMMENT,
            /** After <code>&lt;?</code>, as long as the target can be <code>xml</code> */
            PROCESSING_INSTRUCTION_START,
            PROCESSING_INSTRUCTION,
            XML_DECLARATION,
            ROOT_ELEMENT
        }

        private static final String XML_DECLARATION_TARGET = "xml";

        private final Reader reader;
        private State state = State.MISC;
        /** The number of characters in front of the current one that can belong to the end of the markup */
        private int endLength;
        /**
         * The number of characters of the target of the current processing instruction that match the one of the XML
         * declaration
         */
        private int targetLength;
        /** The quotation mark of the current value in the XML declaration, or 0 outside of a value */
        private char quote;

        PrologReader(Reader reader) {
            this.reader = reader;
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            int count = reader.read(buffer, offset, length);
            for (int i = offset; i < offset + count && state != State.ROOT_ELEMENT; i++) {
                state = next(buffer[i]);
            }
            return count;
        }

        private State next(char c) throws IOException {
            switch (state) {
                case MISC:
                    // Any other text is not well-formed here and left to the parser
                    return c == '<' ? State.MARKUP : State.MISC;
                case MARKUP:
                    endLength = 0;
                    targetLength = 0;
                    return c == '!' ? State.DECLARATION
                            : c == '?' ? State.PROCESSING_INSTRUCTION_START : State.ROOT_ELEMENT;
                case DECLARATION:
                    return requireComment(c, State.COMMENT_START);
                case COMMENT_START:
                    return requireComment(c, State.COMMENT);
                case COMMENT:
                    if (c == '>' && endLength >= 2) {
                        return State.MISC;
                    }
                    endLength = c == '-' ? endLength + 1 : 0;
                    return State.COMMENT;
                case PROCESSING_INSTRUCTION_START:
                    if (targetLength < XML_DECLARATION_TARGET.length()) {
                        if (c == XML_DECLARATION_TARGET.charAt(targetLength)) {
                            targetLength++;
                            return State.PROCESSING_INSTRUCTION_START;
                        }
                    } else if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                        quote = 0;
                        return State.XML_DECLARATION;
                    }
                    return endProcessingInstruction(c, State.PROCESSING_INSTRUCTION);
                case PROCESSING_INSTRUCTION:
                    return endProcessingInstruction(c, State.PROCESSING_INSTRUCTION);
                case XML_DECLARATION:
                    if (quote == 0) {
                        quote = c == '"' || c == '\'' ? c : 0;
                        return endProcessingInstruction(c, State.XML_DECLARATION);
                    }
                    if (c == '?' || c == '<' || c == '>') {
                        // Not allowed in any value. A parser can end the declaration here, or continue to read the
                        // value.
                        throw new DoctypeException("XML declaration contains an invalid value");
                    }
                    quote = c == quote ? 0 : quote;
                    return State.XML_DECLARATION;
                default:
                    return state;
            }
        }

        private State endProcessingInstruction(char c, State state) {
            if (c == '>' && endLength == 1) {
                return State.MISC;
            }
            endLength = c == '?' ? 1 : 0;
            return state;
        }

        private static State requireComment(char c, State state) throws IOException {
            if (c != '-') {
                throw new DoctypeException("XML document type declarations are disabled");
            }
            return state;
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }
    }
}
