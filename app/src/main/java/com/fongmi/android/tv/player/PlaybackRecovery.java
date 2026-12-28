package com.fongmi.android.tv.player;

import androidx.media3.common.PlaybackException;

import com.fongmi.android.tv.event.ErrorEvent;

import java.util.HashSet;
import java.util.Set;

public final class PlaybackRecovery {

    private static final int MAX_PLAYER_SWITCHES = 2;

    public enum Action {
        RETRY,
        TOGGLE_DECODE,
        RELOAD_EXO,
        SWITCH_PLAYER,
        ADVANCE
    }

    private int retryAttempts;
    private int playerSwitches;
    private final Set<Integer> attemptedPlayers = new HashSet<>();
    private boolean decodeToggled;
    private boolean formatFallback;

    public Action next(ErrorEvent error, PlaybackController players, boolean hasPlayableItem) {
        return next(error, players, hasPlayableItem, true);
    }

    public Action next(ErrorEvent error, PlaybackController players, boolean hasPlayableItem, boolean allowPlayerSwitch) {
        return next(error, players.isExo(), players.getPlayer(), hasPlayableItem, allowPlayerSwitch);
    }

    Action next(ErrorEvent error, boolean exo, int player, boolean hasPlayableItem) {
        return next(error, exo, player, hasPlayableItem, true);
    }

    public Action next(ErrorEvent error, boolean exo, int player, boolean hasPlayableItem, boolean allowPlayerSwitch) {
        attemptedPlayers.add(player);
        boolean unrecognized = exo && isUnrecognizedContainer(error) && error.getRetry() > 0;
        // Reloading with another format is its own step: an earlier network retry must not use it up.
        // HTTP already selected the extractor from the response. Reopening it with
        // an HLS hint would run the same probe and select the same extractor.
        if (unrecognized && !error.isFormatProbed() && !formatFallback) {
            formatFallback = true;
            return Action.RELOAD_EXO;
        }
        // The guessed format can be wrong too; other engines probe the content themselves.
        boolean guessFailed = exo && formatFallback
                && error.getCode() == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED;
        if (!unrecognized && ++retryAttempts <= Math.max(error.getRetry(), 0)) {
            if (error.isDecode() && !decodeToggled) {
                decodeToggled = true;
                return Action.TOGGLE_DECODE;
            }
            if (!(error.isDecode() && decodeToggled)) {
                if (error.isExo() && exo) return Action.RELOAD_EXO;
                return Action.RETRY;
            }
        }
        int nextPlayer = PlayerType.next(player);
        if (hasPlayableItem
                && allowPlayerSwitch
                && error.isUrl()
                && (guessFailed || error.getRetry() > 0 && !isNonSwitchableSourceError(error))
                && playerSwitches < MAX_PLAYER_SWITCHES
                && !attemptedPlayers.contains(nextPlayer)) {
            playerSwitches++;
            retryAttempts = 0;
            decodeToggled = false;
            formatFallback = false;
            return Action.SWITCH_PLAYER;
        }
        retryAttempts = 0;
        decodeToggled = false;
        playerSwitches = 0;
        attemptedPlayers.clear();
        formatFallback = false;
        return Action.ADVANCE;
    }

    private static boolean isUnrecognizedContainer(ErrorEvent error) {
        int code = error.getCode();
        return code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED;
    }

    private static boolean isNonSwitchableSourceError(ErrorEvent error) {
        int code = error.getCode();
        return code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED;
    }

    public void reset() {
        retryAttempts = 0;
        playerSwitches = 0;
        attemptedPlayers.clear();
        decodeToggled = false;
        formatFallback = false;
    }
}
