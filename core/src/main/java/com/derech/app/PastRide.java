package com.derech.app;

/** A ride the user has taken, or is on. */
final class PastRide {
    Trip.Leg leg;
    long boardedAt;
    // When the rider got on and off, or 0 if unknown.
    long leftAt;
    long boardDelay;
    long leaveDelay;
    // True if the bus reported it, false if it was inferred from the phone.
    boolean live;
}
