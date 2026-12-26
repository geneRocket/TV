package com.fongmi.android.tv.player;

import androidx.media3.common.PlaybackException;

import com.fongmi.android.tv.event.ErrorEvent;

import java.util.HashSet;
import java.util.Set;

public final class PlaybackRecovery {

    private static final int MAX_ERRORS = 20;
    private static final int MAX_PLAYER_SWITCHES = 2;

    public enum Action {
        RETRY,
        TOGGLE_DECODE,
        RELOAD_EXO,
        SWITCH_PLAYER,
        ADVANCE,
        STOP
    }

    private int errors;
    private int retryAttempts;
    private int playerSwitches;
    private final Set<Integer> attemptedPlayers = new HashSet<>();
    private boolean decodeToggled;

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
        if (++errors > MAX_ERRORS) {
            reset();
            return Action.STOP;
        }
        attemptedPlayers.add(player);
        if (++retryAttempts <= Math.max(error.getRetry(), 0)) {
            if (error.isDecode() && exo && !decodeToggled) {
                decodeToggled = true;
                return Action.TOGGLE_DECODE;
            }
            if (error.isExo() && exo) return Action.RELOAD_EXO;
            return Action.RETRY;
        }
        if (hasPlayableItem
                && allowPlayerSwitch
                && error.isUrl()
                && error.getRetry() > 0
                && !isNonSwitchableSourceError(error)
                && playerSwitches < MAX_PLAYER_SWITCHES
                && player != PlayerType.SYSTEM
                && !attemptedPlayers.contains(PlayerType.next(player))) {
            playerSwitches++;
            retryAttempts = 0;
            decodeToggled = false;
            return Action.SWITCH_PLAYER;
        }
        retryAttempts = 0;
        decodeToggled = false;
        playerSwitches = 0;
        attemptedPlayers.clear();
        return Action.ADVANCE;
    }

    private static boolean isNonSwitchableSourceError(ErrorEvent error) {
        int code = error.getCode();
        return code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED;
    }

    public void reset() {
        errors = 0;
        retryAttempts = 0;
        playerSwitches = 0;
        attemptedPlayers.clear();
        decodeToggled = false;
    }
}
