package com.zorlu.salon;

/** One sequence per selection. Brief playback before another failure must not loop forever. */
final class PlaybackAttempts {
    private static final int LIMIT=5;
    private static final long STABLE_MS=10_000;
    private int number;
    private long started, readySince=-1;

    void reset(){number=0;readySince=-1;}
    void ready(long now){if(readySince<0)readySince=now;}
    boolean stable(long now){return readySince>=0&&now-readySince>=STABLE_MS;}
    boolean begin(long now){
        if(stable(now))reset();
        if(number>=LIMIT)return false;
        number++;
        started=now;
        readySince=-1;
        return true;
    }
    String label(){return LIMIT+"-"+number;}
    long delayAfterFailure(long now){
        // Leave fast failures visible and space out repeated connection requests.
        long interval=number==LIMIT?500:400L*number;
        return Math.max(0,interval-(now-started));
    }
}
