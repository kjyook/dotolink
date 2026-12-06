package com.pinpop.placeresolution.infrastructure.neutral;

import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcOperations;

/** A committed binding survives proof reissue and a new request key. Source decryption stays with its owner. */
public final class JdbcNeutralProofAuthority implements NeutralProofAuthority {
    private final JdbcOperations jdbc;private final SourceReader sources;
    public JdbcNeutralProofAuthority(JdbcOperations jdbc,SourceReader sources){this.jdbc=java.util.Objects.requireNonNull(jdbc);this.sources=java.util.Objects.requireNonNull(sources);}
    @Override public Optional<String> committedSelectionDigest(UUID owner,UUID epoch,String kind,UUID context,long revision,String candidate,long deadline) {
        var rows=jdbc.query(connection->{
            if(deadline-System.nanoTime()<=0)throw new IllegalStateException("selection binding deadline elapsed");
            var statement=connection.prepareStatement("""
                    select encode(candidate_selection_digest,'hex') from pinpop.place_selection_bindings
                    where owner_id=? and data_epoch=? and selection_context_kind=? and selection_context_id=?
                    and selection_context_revision=? and candidate_id=?
                    """);
            statement.setQueryTimeout(3);statement.setObject(1,owner);statement.setObject(2,epoch);statement.setString(3,kind);
            statement.setObject(4,context);statement.setLong(5,revision);statement.setString(6,candidate);return statement;
        },(rs,ignored)->rs.getString(1));
        if(rows.size()>1)throw new IllegalStateException("invalid stable selection binding");return rows.stream().findFirst();
    }
    @Override public Source source(UUID owner,UUID epoch,UUID job,long revision,long deadline){return sources.read(owner,epoch,job,revision,deadline);}
}
