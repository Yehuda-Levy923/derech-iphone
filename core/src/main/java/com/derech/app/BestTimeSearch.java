package com.derech.app;

import java.util.List;

/** A search for the best time to leave, on one day or over several. It works in short steps. */
interface BestTimeSearch {
    /** Does the next part of the work. Answers whether there is more. */
    boolean step();

    /** About how much of the work is done, from 0 to 1. */
    double progress();

    /** What to say while it works. */
    String progressText();

    /** Whether the live times are still those that the results were planned with. */
    boolean isUpToDate();

    List<Footpaths.Unknown> unknownWalks();

    /**
     * The results.
     *
     * @param shown which time to show in full if there are several days, since midnight, or -1 for the best one
     */
    Json view(int shown);
}
