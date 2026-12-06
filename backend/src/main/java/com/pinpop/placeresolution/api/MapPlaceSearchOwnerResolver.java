package com.pinpop.placeresolution.api;
import java.util.UUID;
import org.springframework.security.core.Authentication;
@FunctionalInterface public interface MapPlaceSearchOwnerResolver {UUID owner(Authentication authentication);}
