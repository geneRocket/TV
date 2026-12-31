package com.fongmi.android.tv.player;

import androidx.media3.common.PlaybackException;

import com.fongmi.android.tv.event.ErrorEvent;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PlaybackRecoveryTest {

    @Test public void htmlSkipsBothReloadAndPlayerSwitch() {
        ErrorEvent error = PlaybackController.exoSourceError("https://example.org/play",
                PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE);
        assertEquals(PlaybackRecovery.Action.ADVANCE, new PlaybackRecovery().next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void probedContainerFailureHonorsPlayerSwitchSettingWithoutGuessingHls() {
        int code = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED;
        ErrorEvent error = PlaybackController.exoSourceError("HTTPS://example.org/play", code);
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, new PlaybackRecovery().next(error, true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.ADVANCE, new PlaybackRecovery().next(error, true, PlayerType.EXO, true, false));
        ErrorEvent local = PlaybackController.exoSourceError("file:///playlist", code);
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, new PlaybackRecovery().next(local, true, PlayerType.EXO, true, true));
    }

    @Test public void httpNetworkErrorsStillRetry() {
        ErrorEvent error = PlaybackController.exoSourceError("http://example.org/play",
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT);
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, new PlaybackRecovery().next(error, true, PlayerType.EXO, true, true));
    }

    @Test
    public void decodeFallbackIsAttemptedOnlyOncePerPlayback() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 1, 4001);

        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, false));
        assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, false));
    }

    @Test
    public void resetStartsAFreshRecoverySequence() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 1, 4001);

        recovery.next(error, true, PlayerType.EXO, true);
        recovery.reset();

        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true));
    }

    @Test public void explicitPlayerStillRetriesButDoesNotSwitchEngines() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 1, 4001);
        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true, false));
        assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true, false));
    }

    @Test public void defaultPlayerCanStillSwitchEnginesAfterRetry() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 1, 4001);
        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void badHttpStatusSkipsEngineSwitchAndAdvances() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 1, 2004);
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(error, true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void malformedManifestSkipsRetryAndEngineSwitch() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 0, 3002);
        assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void advancesPastTwentyErrorsWithoutGlobalBudgetCap() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 0, 3002);
        for (int i = 0; i < 30; i++) {
            assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true, true));
        }
    }

    @Test public void systemPlayerFallsBackToExoThenIjk() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = ErrorEvent.url(1);
        assertEquals(PlaybackRecovery.Action.RETRY, recovery.next(error, false, PlayerType.SYSTEM, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(error, false, PlayerType.SYSTEM, true, true));
        assertEquals(PlayerType.EXO, PlayerType.next(PlayerType.SYSTEM));
        assertEquals(PlayerType.IJK, PlayerType.next(PlayerType.EXO));
        assertEquals(PlayerType.MPV, PlayerType.next(PlayerType.IJK));
        assertEquals(PlayerType.EXO, PlayerType.next(PlayerType.MPV));
    }

    @Test public void exoDecodeErrorSkipsRedundantReloadAfterToggle() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = new ErrorEvent(ErrorEvent.Type.URL, 2, 4001);
        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void ijkErrorsPreserveDecodeTimeoutAndIoSemantics() {
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackController.mapIjkErrorCode(1, tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_ERROR_UNSUPPORTED));
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackController.mapIjkErrorCode(1, tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_ERROR_TIMED_OUT));
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackController.mapIjkErrorCode(1, tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_ERROR_MALFORMED));
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackController.mapIjkErrorCode(1, tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_ERROR_IO));
    }

    @Test public void unrecognizedContainerGetsAFormatReloadAfterAnEarlierRetry() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(ErrorEvent.url(1, 2001), true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(ErrorEvent.url(1, 3003), true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(ErrorEvent.url(1, 3003), true, PlayerType.EXO, true, true));
    }

    @Test public void wrongFormatGuessStillReachesTheNextEngine() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(ErrorEvent.url(1, 3003), true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(ErrorEvent.url(0, 3002), true, PlayerType.EXO, true, true));
    }

    @Test public void audioOutputFailureTriesTheOtherDecoderFirst() {
        PlaybackRecovery recovery = new PlaybackRecovery();
        ErrorEvent error = ErrorEvent.url(1, 5001);
        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(error, true, PlayerType.EXO, true, true));
    }

    @Test public void missingOrExpiredHlsSegmentRetriesOnceThenAdvances() {
        for (int status : new int[]{403, 404}) {
            androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException failure =
                    new androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
                            status, "segment", null, java.util.Collections.emptyMap(), null, new byte[0]);
            ErrorEvent error = PlaybackController.exoSourceError("https://cdn.test/index.m3u8", failure.reason);
            PlaybackRecovery recovery = new PlaybackRecovery();
            assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(error, true, PlayerType.EXO, true));
            assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true));
        }
    }

    @Test public void segmentTimeoutAllowsPlayerFallbackAfterReload() {
        ErrorEvent error = PlaybackController.exoSourceError("https://cdn.test/index.m3u8",
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT);
        PlaybackRecovery recovery = new PlaybackRecovery();
        assertEquals(PlaybackRecovery.Action.RELOAD_EXO, recovery.next(error, true, PlayerType.EXO, true));
        assertEquals(PlaybackRecovery.Action.SWITCH_PLAYER, recovery.next(error, true, PlayerType.EXO, true));
    }

    @Test public void audioTrackInitializationFailureCannotLoopBetweenDecoders() {
        ErrorEvent error = PlaybackController.exoSourceError("https://cdn.test/play",
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED);
        PlaybackRecovery recovery = new PlaybackRecovery();
        assertEquals(PlaybackRecovery.Action.TOGGLE_DECODE, recovery.next(error, true, PlayerType.EXO, true));
        assertEquals(PlaybackRecovery.Action.ADVANCE, recovery.next(error, true, PlayerType.EXO, true, false));
    }

    @Test public void persistentFailuresCannotCycleBackToAnAlreadyTriedPlayer() {
        for (int first : new int[]{PlayerType.EXO, PlayerType.MPV, PlayerType.IJK}) {
            PlaybackRecovery recovery = new PlaybackRecovery();
            java.util.Set<Integer> tried = new java.util.HashSet<>();
            int player = first;
            tried.add(first);
            PlaybackRecovery.Action action = null;
            for (int i = 0; i < 12; i++) {
                action = recovery.next(ErrorEvent.url(2, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
                        player == PlayerType.EXO, player, true, true);
                if (action == PlaybackRecovery.Action.ADVANCE) break;
                if (action == PlaybackRecovery.Action.SWITCH_PLAYER) {
                    player = PlayerType.next(player);
                    org.junit.Assert.assertTrue(tried.add(player));
                }
            }
            assertEquals(3, tried.size());
            assertEquals(PlaybackRecovery.Action.ADVANCE, action);
        }
    }
}
