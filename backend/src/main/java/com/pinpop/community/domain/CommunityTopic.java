package com.pinpop.community.domain;

/** Closed topic set (D2); every topic requires one to five places. */
public enum CommunityTopic {
    FOOD, CAFE, PLAY, FREE;

    public static CommunityTopic parse(String value) {
        if (value == null) return null;
        for (var topic : values()) if (topic.name().equals(value)) return topic;
        return null;
    }
}
