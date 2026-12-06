package com.pinpop.savedplacecard.api;
import java.util.UUID;
import org.springframework.security.core.Authentication;
@FunctionalInterface public interface MapPlaceSaveOwnerResolver {UUID owner(Authentication authentication);}
