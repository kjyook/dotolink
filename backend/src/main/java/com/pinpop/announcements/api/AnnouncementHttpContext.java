package com.pinpop.announcements.api;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases.Actor;
public interface AnnouncementHttpContext { Actor actor(); boolean enabled(boolean operator); }
