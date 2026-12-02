package xyz.wewin.autumn.data.jdbc.spring;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringConnectionSourceLifecycleTests {

	@AfterEach
	void clearSynchronization() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void nestedOperationsReuseOneConnectionAndReleaseOnlyAtTheOutermostEnd() throws SQLException {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		when(dataSource.getConnection()).thenReturn(connection);
		SpringConnectionSource source = new SpringConnectionSource(dataSource);

		source.beginOperation();
		assertThat(source.getConnection()).isSameAs(connection);
		source.beginOperation();
		assertThat(source.getConnection()).isSameAs(connection);
		source.endOperation();
		verify(dataSource, times(1)).getConnection();
		verify(connection, never()).close();

		source.endOperation();
		verify(connection, times(1)).close();
	}

	@Test
	void manualTransactionIsNotReleasedByOperationBoundary() throws SQLException {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		when(dataSource.getConnection()).thenReturn(connection);
		SpringConnectionSource source = new SpringConnectionSource(dataSource);

		source.begin();
		source.beginOperation();
		source.getConnection();
		source.endOperation();
		verify(connection, never()).close();

		source.commit();
		verify(connection).commit();
		verify(connection).setAutoCommit(true);
		verify(connection).close();
	}

	@Test
	void closeRollsBackUnfinishedManualTransaction() throws SQLException {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		when(dataSource.getConnection()).thenReturn(connection);
		SpringConnectionSource source = new SpringConnectionSource(dataSource);

		source.begin();
		source.getConnection();
		source.close();

		verify(connection).rollback();
		verify(connection).setAutoCommit(true);
		verify(connection).close();
	}
}
