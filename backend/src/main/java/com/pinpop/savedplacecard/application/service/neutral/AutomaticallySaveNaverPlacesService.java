package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.application.port.in.AutomaticallySaveNaverPlacesUseCase;
import java.util.*;

/** Shares the exact manual preflight, writes, stable selection bindings, rewards and enrichment scheduling. */
public final class AutomaticallySaveNaverPlacesService implements AutomaticallySaveNaverPlacesUseCase {
    private final NeutralPlaceBatchCore core;
    public AutomaticallySaveNaverPlacesService(NeutralPlaceBatchCore core){this.core=Objects.requireNonNull(core);}
    @Override public Saved save(Command command) {
        var result=core.saveAutomatically(command);
        var created=new HashSet<UUID>();var linked=new HashSet<UUID>();var all=new HashSet<UUID>();
        for(var item:result.saved().items()){
            all.add(item.cardId());
            if("CREATED".equals(item.outcome()))created.add(item.cardId());
            else if("SOURCE_ATTACHED".equals(item.outcome()))linked.add(item.cardId());
        }
        linked.removeAll(created);
        return new Saved(all.size(),created.size(),linked.size(),result.selectionDigest());
    }
}
