package com.fongmi.android.tv.model;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SearchCancellationTest {
    @Test public void wrappedSpiderCancellationDoesNotPenalizeSite() {
        for (Throwable cause : new Throwable[]{new CancellationException(), new InterruptedException(),
                new IOException("Canceled"), new InterruptedIOException("Request cancelled")}) {
            assertTrue(SiteViewModel.isSearchCancellation(new ExecutionException(new RuntimeException(cause))));
        }
    }

    @Test public void ordinaryNetworkFailuresStillAffectHealth() {
        assertFalse(SiteViewModel.isSearchCancellation(new ExecutionException(new SocketTimeoutException("timeout"))));
        assertFalse(SiteViewModel.isSearchCancellation(new IOException("Connection reset")));
    }

    @Test public void interruptedWorkerKeepsItsInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            assertTrue(SiteViewModel.isSearchCancellation(new IOException("Socket closed")));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
