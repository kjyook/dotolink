package com.pinpop.savedplacecard.application.port.out.query.mappreviewv2;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.mappreviewv2.SavedPlaceMapPreviewQueryPolicy.KeysetPosition;

/** Owner-bound opaque continuation boundary. */
public interface SavedPlaceMapPreviewCursorPort {

	Verification verify(String cursor, UUID ownerId);

	String issue(UUID ownerId, KeysetPosition position);

    default Verification verify(String cursor, UUID ownerId, boolean includeUserConfirmed) {
        if (includeUserConfirmed) throw new UnsupportedOperationException("Inclusive cursor not configured");
        return verify(cursor,ownerId);
    }
    default String issue(UUID ownerId, KeysetPosition position, boolean includeUserConfirmed) {
        if (includeUserConfirmed) throw new UnsupportedOperationException("Inclusive cursor not configured");
        return issue(ownerId,position);
    }

	default Verification verify(String cursor, UUID ownerId, boolean inclusive, boolean includeAddress) {
        if (includeAddress) throw new UnsupportedOperationException("Address cursor not configured");
        return verify(cursor, ownerId, inclusive);
    }
    default String issue(UUID ownerId, KeysetPosition position, boolean inclusive, boolean includeAddress) {
        if (includeAddress) throw new UnsupportedOperationException("Address cursor not configured");
        return issue(ownerId, position, inclusive);
    }

    default Verification verify(String cursor, UUID ownerId, boolean inclusive, boolean includeAddress, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map cursor not configured");
        return verify(cursor, ownerId, inclusive, includeAddress);
    }

    default String issue(UUID ownerId, KeysetPosition position, boolean inclusive, boolean includeAddress, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map cursor not configured");
        return issue(ownerId, position, inclusive, includeAddress);
    }

    default Verification verify(String cursor,UUID owner,boolean personal,boolean address,boolean maps,UUID dataEpoch){if(dataEpoch!=null)throw new UnsupportedOperationException("Neutral map cursor not configured");return verify(cursor,owner,personal,address,maps);}
    default String issue(UUID owner,KeysetPosition position,boolean personal,boolean address,boolean maps,UUID dataEpoch){if(dataEpoch!=null)throw new UnsupportedOperationException("Neutral map cursor not configured");return issue(owner,position,personal,address,maps);}

    default Verification verify(String cursor,UUID owner,boolean personal,boolean address,boolean maps,UUID epoch,String contract){if(!"neutral-v1".equals(contract))throw new UnsupportedOperationException("Public map cursor not configured");return verify(cursor,owner,personal,address,maps,epoch);}
    default String issue(UUID owner,KeysetPosition position,boolean personal,boolean address,boolean maps,UUID epoch,String contract){if(!"neutral-v1".equals(contract))throw new UnsupportedOperationException("Public map cursor not configured");return issue(owner,position,personal,address,maps,epoch);}

	sealed interface Verification {

		record Verified(KeysetPosition position) implements Verification {
			public Verified {
				Objects.requireNonNull(position, "position");
			}
		}

		record Invalid() implements Verification {
		}
	}
}
