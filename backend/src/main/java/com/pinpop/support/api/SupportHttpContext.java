package com.pinpop.support.api;
import com.pinpop.support.application.port.in.SupportUseCases.Actor;
/** Auth principal mapping and static serving gates are supplied by the composition root. */
public interface SupportHttpContext { Actor actor(); boolean enabled(boolean operator); }
