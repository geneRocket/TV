package com.fongmi.android.tv.player.exo;

import androidx.media3.datasource.DefaultHttpDataSource;

import org.junit.Test;

import okhttp3.HttpUrl;

import static org.junit.Assert.assertTrue;

public class MediaSourceFactoryTest {

    @Test
    public void authenticatedPlaylistKeepsScopedOkHttpEvenWithDefaultHttpSetting() {
        HttpUrl playlist = HttpUrl.get("https://alice:secret@media.example/master.m3u8");
        assertTrue(MediaSourceFactory.buildHttpDataSourceFactory(0, playlist) instanceof MyOkhttpDataSource.Factory);
    }

    @Test
    public void unauthenticatedSourceUsesTheSelectedHttpFactory() {
        assertTrue(MediaSourceFactory.buildHttpDataSourceFactory(0, null) instanceof DefaultHttpDataSource.Factory);
        assertTrue(MediaSourceFactory.buildHttpDataSourceFactory(1, null) instanceof MyOkhttpDataSource.Factory);
    }

    @Test
    public void removeAdUsesOkHttpFactoryEvenWithDefaultHttpSetting() {
        assertTrue(MediaSourceFactory.buildHttpDataSourceFactory(0, null, true) instanceof MyOkhttpDataSource.Factory);
        assertTrue(MediaSourceFactory.buildHttpDataSourceFactory(0, null, false) instanceof DefaultHttpDataSource.Factory);
    }
}
