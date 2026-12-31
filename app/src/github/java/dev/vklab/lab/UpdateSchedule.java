package dev.vklab.lab;

final class UpdateSchedule {
    static final long DAY=86_400_000L;
    static long backoff(int failures){
        return Math.min(DAY,900_000L << Math.max(0,Math.min(7,failures-1)));
    }
    static boolean due(long now,long next){
        return next<=now||next>now+DAY; // also recover from a wall-clock reset
    }
}
