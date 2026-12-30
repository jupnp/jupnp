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
package org.jupnp.support.contentdirectory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.jupnp.model.types.ErrorCode;
import org.jupnp.model.types.UnsignedIntegerFourBytes;
import org.jupnp.support.model.BrowseFlag;
import org.jupnp.support.model.BrowseResult;
import org.jupnp.support.model.SortCriterion;

class ContentDirectoryServiceFailureTest {

    private static final UnsignedIntegerFourBytes ZERO = new UnsignedIntegerFourBytes(0);

    @Test
    void messageOfCauseIsNotReported() {
        assertFailure("java.lang.IllegalStateException", new IllegalStateException(new IOException("Internal detail")));
    }

    @Test
    void messageOfFailureIsReported() {
        assertFailure("java.lang.IllegalStateException: Library is not available",
                new IllegalStateException("Library is not available", new IOException("Internal detail")));
        assertFailure("java.lang.IllegalStateException: Library is not available",
                new IllegalStateException("Library is not available"));
    }

    private static void assertFailure(String expected, RuntimeException failure) {
        AbstractContentDirectoryService service = new AbstractContentDirectoryService() {
            @Override
            public BrowseResult browse(String objectID, BrowseFlag browseFlag, String filter, long firstResult,
                    long maxResults, SortCriterion[] orderBy) {
                throw failure;
            }

            @Override
            public BrowseResult search(String containerId, String searchCriteria, String filter, long firstResult,
                    long maxResults, SortCriterion[] orderBy) {
                throw failure;
            }
        };

        ContentDirectoryException browse = assertThrows(ContentDirectoryException.class,
                () -> service.browse("0", BrowseFlag.METADATA.toString(), "*", ZERO, ZERO, ""));
        ContentDirectoryException search = assertThrows(ContentDirectoryException.class,
                () -> service.search("0", "*", "*", ZERO, ZERO, ""));

        String message = new ContentDirectoryException(ErrorCode.ACTION_FAILED, expected).getMessage();
        assertEquals(message, browse.getMessage());
        assertEquals(message, search.getMessage());
    }
}
