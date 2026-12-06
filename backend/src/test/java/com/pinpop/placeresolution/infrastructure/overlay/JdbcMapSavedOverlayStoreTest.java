package com.pinpop.placeresolution.infrastructure.overlay;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class JdbcMapSavedOverlayStoreTest {
    private final UUID owner = UUID.randomUUID(), card = UUID.randomUUID();
    private final DataSource source = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement statement = mock(PreparedStatement.class);
    private final ResultSet rows = mock(ResultSet.class);
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final JdbcMapSavedOverlayStore store = new JdbcMapSavedOverlayStore(source);

    @BeforeEach
    void borrowedConnection() throws SQLException {
        when(source.getConnection()).thenReturn(connection);
        when(connection.getNetworkTimeout()).thenReturn(42000);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, false);
        when(rows.getString(1)).thenReturn("811");
        when(rows.getObject(2, UUID.class)).thenReturn(card);
    }

    @Test
    void socketAndStatementUseRemainingBudgetAndBorrowedSettingsAreRestored() throws SQLException {
        assertThat(store.find(owner, List.of("811"), deadline(), cancelled::get)).isEqualTo(Map.of("811", card));
        var timeouts = ArgumentCaptor.forClass(Integer.class);
        verify(connection, times(3)).setNetworkTimeout(any(), timeouts.capture());
        assertThat(timeouts.getAllValues().subList(0, 2)).allSatisfy(value -> assertThat(value).isBetween(1, 2000));
        assertThat(timeouts.getAllValues().getLast()).isEqualTo(42000);
        verify(statement).setQueryTimeout(intThat(value -> value >= 1 && value <= 2));
        verify(statement).setObject(1, owner);
        verify(statement).setString(2, "811");
        verify(connection).close();
    }

    @Test
    void cancellationDuringConnectionWaitNeverStartsSql() throws SQLException {
        when(source.getConnection()).thenAnswer(call -> { cancelled.set(true); return connection; });
        assertThatThrownBy(() -> store.find(owner, List.of("811"), deadline(), cancelled::get)).isInstanceOf(CancellationException.class);
        verify(connection, never()).prepareStatement(anyString());
        verify(connection, never()).setNetworkTimeout(any(), anyInt());
        verify(connection).close();
    }

    @Test
    void expiredDeadlineAfterConnectionWaitNeverStartsSql() throws SQLException {
        long deadline = deadline();
        when(source.getConnection()).thenAnswer(call -> {
            TimeUnit.NANOSECONDS.sleep(Math.max(0, deadline - System.nanoTime()) + 1_000_000);
            return connection;
        });
        assertThatThrownBy(() -> store.find(owner, List.of("811"), deadline, cancelled::get)).isInstanceOf(CancellationException.class);
        verify(connection, never()).prepareStatement(anyString());
        verify(connection).close();
    }

    @Test
    void statementFailureRestoresTimeoutAndClosesTheConnection() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLException("synthetic I/O timeout", "08006"));
        assertThatThrownBy(() -> store.find(owner, List.of("811"), deadline(), cancelled::get)).isInstanceOf(IllegalStateException.class);
        verify(connection).setNetworkTimeout(any(), eq(42000));
        verify(connection).close();
    }

    @Test
    void failedRestorationAbortsInsteadOfReturningAlteredSettingsToThePool() throws SQLException {
        doThrow(new SQLException("synthetic restore failure")).when(connection).setNetworkTimeout(any(), eq(42000));
        assertThatThrownBy(() -> store.find(owner, List.of("811"), deadline(), cancelled::get)).isInstanceOf(IllegalStateException.class);
        verify(connection).abort(any());
        verify(connection).close();
    }

    @Test
    void expiredRequestDoesNotBorrowAConnection() throws SQLException {
        assertThatThrownBy(() -> store.find(owner, List.of("811"), System.nanoTime() - 1, cancelled::get)).isInstanceOf(CancellationException.class);
        verify(source, never()).getConnection();
    }

    private static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(2); }
}
