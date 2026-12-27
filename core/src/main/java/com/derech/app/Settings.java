package com.derech.app;

/** The user's choices that affect routes. The page stores them. */
final class Settings {
    private static final double[] METRES_PER_SECOND = {0.95, 1.25, 1.6};

    static int maxWalk = 1000;
    static int changeSeconds = 120;
    static int pace = 1;
    static boolean trains = true;
    static int aim = Planner.FAST;
    static int spareAtFirstStop = 120;
    static boolean tremp;
    static int discount;

    static void read(Args args) {
        maxWalk = args.number("walk", maxWalk);
        changeSeconds = args.number("change", changeSeconds);
        pace = args.number("pace", pace);
        trains = args.is("trains");
        aim = args.number("aim", aim);
        spareAtFirstStop = args.number("early", spareAtFirstStop);
        tremp = args.is("tremp");
        discount = args.number("discount", discount);
        Names.hebrew = args.is("hebrew");
        IsraelTime.twelveHour = args.is("twelveHour");
        Live.learning = args.is("learn");
        Live.clockOffset = args.time("clockOffset");
    }

    static Planner.Options options() {
        Planner.Options options = new Planner.Options();
        options.maxWalk = maxWalk;
        options.changeSeconds = changeSeconds;
        options.trains = trains;
        options.speed = speed();
        options.aim = usable(aim);
        options.fareProfile = discount;
        return options;
    }

    /** Without prices there is no cheapest route to look for. */
    static int usable(int aim) {
        return aim == Planner.CHEAP && discount == Fares.HIDDEN ? Planner.FAST : aim;
    }

    static double speed() {
        return METRES_PER_SECOND[pace];
    }
}
