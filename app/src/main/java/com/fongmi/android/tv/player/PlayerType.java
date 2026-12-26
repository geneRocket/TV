package com.fongmi.android.tv.player;

public final class PlayerType {
    public static final int SYSTEM = 0;
    public static final int IJK = 1;
    public static final int EXO = 2;
    public static final int MPV = 3;

    private PlayerType() {}

    static int next(int type) {
        switch (type) {
            case EXO: return IJK;
            case IJK: return MPV;
            default: return EXO;
        }
    }

    public static boolean isExo(int type) { return type == EXO; }
    public static boolean isIjk(int type) { return type == SYSTEM || type == IJK; }
}
