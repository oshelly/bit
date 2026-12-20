package com.platform.core.domain;

/** Confirmed increment of a daily counter. Compensation must target exactly this key and amount. */
public record LimitReservation(String key, long units) {
}
