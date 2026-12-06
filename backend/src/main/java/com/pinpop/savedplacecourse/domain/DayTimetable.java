package com.pinpop.savedplacecourse.domain;

import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** A single day's edited values; provider estimates and original prompts are not save constraints. */
public record DayTimetable(List<Stop> stops) {
    public record Stop(UUID cardId, LocalTime arrivalTime, int stayMinutes, int travelMinutesToNext) { }
    public DayTimetable {
        stops = List.copyOf(stops);
        if (stops.isEmpty() || stops.size() > 10) invalid();
        var ids = new HashSet<UUID>();
        int earliest = 0;
        for (int i = 0; i < stops.size(); i++) {
            Stop stop = stops.get(i);
            if (stop.cardId() == null || !ids.add(stop.cardId()) || stop.arrivalTime() == null
                    || stop.arrivalTime().getSecond() != 0 || stop.arrivalTime().getNano() != 0
                    || stop.stayMinutes() < 1 || stop.stayMinutes() > 1440
                    || stop.travelMinutesToNext() < 0 || stop.travelMinutesToNext() > 1440
                    || i == stops.size() - 1 && stop.travelMinutesToNext() != 0) invalid();
            int arrival = stop.arrivalTime().getHour() * 60 + stop.arrivalTime().getMinute();
            int next = arrival + stop.stayMinutes() + stop.travelMinutesToNext();
            if (arrival < earliest || next >= 1440) invalid();
            earliest = next;
        }
    }
    public List<UUID> cardIds() { return stops.stream().map(Stop::cardId).toList(); }
    public LocalTime startTime() { return stops.getFirst().arrivalTime(); }
    private static void invalid() { throw new IllegalArgumentException("invalid day timetable"); }
}
