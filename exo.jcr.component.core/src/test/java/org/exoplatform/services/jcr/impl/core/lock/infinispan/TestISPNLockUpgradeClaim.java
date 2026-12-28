/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */
package org.exoplatform.services.jcr.impl.core.lock.infinispan;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;

import javax.jcr.RepositoryException;
import javax.sql.DataSource;

import org.exoplatform.services.database.utils.JDBCUtils;
import org.exoplatform.services.jcr.config.ContainerEntry;
import org.exoplatform.services.jcr.config.LockManagerEntry;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.impl.storage.jdbc.JDBCWorkspaceDataContainer;
import org.hsqldb.jdbc.JDBCDataSource;
import org.infinispan.configuration.cache.ConfigurationBuilder;
import org.infinispan.persistence.jdbc.configuration.JdbcStringBasedStoreConfigurationBuilder;
import org.infinispan.persistence.jdbc.configuration.TableManipulationConfiguration;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

/**
 * The claim of the upgrade of a lock store between nodes that start together, each one an upgrade on the same
 * database: the rename of the old table that one node wins, the claim left without its reserved row, the takeover of a
 * stale claim that one node wins, the claimer replaced by another node, and the old table left beside a claim; and the
 * steps of one node that fall between two steps of another. On HSQLDB here, and on the engines of the integration tests
 * that extend it.
 */
public class TestISPNLockUpgradeClaim
{
   /**
    * The delay of a node that runs beside another one, or reads another node's claim: longer than a loaded machine goes
    * without a heartbeat. A claim to take over at once is written this long ago.
    */
   private static final long STALE_AFTER = TimeUnit.MINUTES.toMillis(1);

   /**
    * The delay of a node that runs alone, short enough for a test to wait it out.
    */
   private static final long SHORT_STALE_AFTER = 300;

   private static final long POLL_INTERVAL = 20;

   /**
    * A schema of another platform on the same database, which the account can see.
    */
   protected static final String OTHER_SCHEMA = "other_platform";

   /**
    * A node that waits for itself does not hold the test.
    */
   @Rule
   public final Timeout timeout = Timeout.seconds(60);

   /**
    * The callers that gave a connection back with autocommit off.
    */
   private final List<String> givenBackWithAutoCommitOff = Collections.synchronizedList(new ArrayList<>());

   private final List<List<String>> releases = Collections.synchronizedList(new ArrayList<>());

   private final ExecutorService executor = Executors.newCachedThreadPool();

   private DataSource dataSource;

   private WorkspaceEntry workspace;

   private TableManipulationConfiguration table;

   private String lockTable;

   private String claimTable;

   /**
    * The columns of the lock table of Infinispan 8.
    */
   private String legacyTable;

   @Before
   public void createDatabase() throws Exception
   {
      dataSource = autoCommitOff() ? handingOutAutoCommitOff(createDataSource()) : createDataSource();
      workspace = new WorkspaceEntry();
      workspace.setName("ws");
      workspace.setUniqueName("repo_ws");
      workspace.setContainer(new ContainerEntry(JDBCWorkspaceDataContainer.class.getName(),
         new ArrayList<>(List.of(new SimpleParameterEntry(JDBCWorkspaceDataContainer.DB_STRUCTURE_TYPE, "single")))));
      LockManagerEntry lockManager = new LockManagerEntry();
      lockManager.putParameterValue(ISPNCacheableLockManagerImpl.INFINISPAN_JDBC_TABLE_NAME, "lk");
      lockManager.putParameterValue(ISPNCacheableLockManagerImpl.INFINISPAN_JDBC_CL_ID_COLUMN_NAME, "id");
      workspace.setLockManager(lockManager);
      JdbcStringBasedStoreConfigurationBuilder store =
         new ConfigurationBuilder().persistence().addStore(JdbcStringBasedStoreConfigurationBuilder.class);
      table = store.table()
                   .tableNamePrefix("lk")
                   .idColumnName("id")
                   .dataColumnName("data")
                   .timestampColumnName("timestamp")
                   .segmentColumnName("segment_id")
                   .create();
      ISPNLockTableHandler tables = new ISPNLockTableHandler(workspace, dataSource);
      lockTable = tables.getTableName("L");
      claimTable = tables.getTableName("U");
      legacyTable = " (id VARCHAR(512) NOT NULL, data " + binaryType()
         + ", timestamp BIGINT NOT NULL, PRIMARY KEY (id))";

      execute("CREATE TABLE JCR_SITEM (ID VARCHAR(96) NOT NULL, PARENT_ID VARCHAR(96), NAME VARCHAR(512),"
         + " I_CLASS INTEGER, CONTAINER_NAME VARCHAR(96), PRIMARY KEY (ID))");
      for (String node : List.of("node1", "node2"))
      {
         execute("INSERT INTO JCR_SITEM VALUES ('ws" + node + "owner', 'ws" + node
            + "', '[http://www.jcp.org/jcr/1.0]lockOwner', 2, 'ws')");
      }
   }

   @After
   public void stop() throws Exception
   {
      executor.shutdownNow();
      executor.awaitTermination(1, TimeUnit.MINUTES);
      dropDatabase();
      assertEquals("Connections given back with autocommit off", List.of(), givenBackWithAutoCommitOff);
   }

   /**
    * Whether the data source hands out its connections with autocommit off, as a pool hands out a connection whose
    * borrower left it off and does not set it back.
    */
   protected boolean autoCommitOff()
   {
      return false;
   }

   private DataSource handingOutAutoCommitOff(DataSource source)
   {
      return proxy(DataSource.class, source, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         Connection connection = (Connection) result;
         connection.setAutoCommit(false);
         String taker = StackWalker.getInstance()
                                   .walk(frames -> frames.filter(frame -> !frame.getClassName().contains("Test"))
                                                         .filter(frame -> frame.getClassName().contains(".lock."))
                                                         .findFirst()
                                                         .map(Object::toString)
                                                         .orElse("the test"));
         return proxy(Connection.class, connection, (taken, connectionMethod, connectionArgs) -> {
            if (connectionMethod.getName().equals("close") && !taken.isClosed() && !taken.getAutoCommit())
            {
               givenBackWithAutoCommitOff.add(taker);
            }
            return invoke(taken, connectionMethod, connectionArgs);
         });
      });
   }

   /**
    * The database of a test, an in-memory HSQLDB one, whose catalog is read apart from the schema changes.
    */
   protected DataSource createDataSource() throws SQLException
   {
      JDBCDataSource hsqldb = new JDBCDataSource();
      hsqldb.setUrl("jdbc:hsqldb:mem:" + UUID.randomUUID());
      hsqldb.setUser("sa");
      hsqldb.setPassword("");
      return catalogApartFromSchemaChanges(hsqldb);
   }

   /**
    * The data source, whose reads of the database metadata never run while a schema change does. The two nodes of a
    * test share one HSQLDB database, which no two nodes of a cluster do: HSQLDB fails a metadata read made while
    * another session renames a table, when it rebuilds its INFORMATION_SCHEMA. The schema changes still run together.
    */
   private static DataSource catalogApartFromSchemaChanges(DataSource dataSource)
   {
      ReadWriteLock catalog = new ReentrantReadWriteLock();
      return proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            if (connectionMethod.getName().equals("getMetaData"))
            {
               return proxy(DatabaseMetaData.class, connection.getMetaData(),
                  (metaData, metaDataMethod, metaDataArgs) -> holding(catalog.writeLock(), metaData, metaDataMethod,
                     metaDataArgs));
            }
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("createStatement"))
            {
               return connectionResult;
            }
            return proxy(Statement.class, (Statement) connectionResult, (sql, sqlMethod, sqlArgs) -> {
               if (sqlMethod.getName().startsWith("execute") && sqlArgs != null && isSchemaChange((String) sqlArgs[0]))
               {
                  return holding(catalog.readLock(), sql, sqlMethod, sqlArgs);
               }
               return invoke(sql, sqlMethod, sqlArgs);
            });
         });
      });
   }

   private static boolean isSchemaChange(String sql)
   {
      return sql.trim().toUpperCase(Locale.ROOT).matches("(?s)(CREATE|ALTER|DROP)\\s.*");
   }

   private static Object holding(Lock lock, Object target, Method method, Object[] args)
      throws Throwable
   {
      lock.lock();
      try
      {
         return invoke(target, method, args);
      }
      finally
      {
         lock.unlock();
      }
   }

   /**
    * The type of the data column of the lock table of Infinispan 8 on the engine.
    */
   protected String binaryType()
   {
      return "VARBINARY(65535)";
   }

   protected void dropDatabase() throws SQLException
   {
      execute("SHUTDOWN");
   }

   /**
    * Drops the tables of a test, on an engine whose database outlives the test.
    */
   protected void dropTables() throws SQLException
   {
      for (String name : List.of(claimTable, lockTable, "JCR_SITEM"))
      {
         if (tableExists(name))
         {
            execute("DROP TABLE " + name);
         }
      }
   }

   @Test
   public void testANodeAloneUpgradesTheOldTableWithoutWaiting() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      Future<Boolean> upgraded = executor.submit(upgrade(dataSource)::run);

      assertTrue(upgraded.get(30, TimeUnit.SECONDS));
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(lockTable));
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testWhatTheLastBorrowerLeftOpenIsNotCommitted() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // Each connection comes with a write its last borrower neither committed nor rolled back
      DataSource pending = proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (method.getName().equals("getConnection"))
         {
            Connection connection = (Connection) result;
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement())
            {
               statement.executeUpdate("INSERT INTO JCR_SITEM (ID, CONTAINER_NAME) VALUES ('" + UUID.randomUUID()
                  + "', 'left')");
            }
         }
         return result;
      });

      assertTrue(upgrade(pending).run());

      assertEquals(0, count("SELECT COUNT(*) FROM JCR_SITEM WHERE CONTAINER_NAME = 'left'"));
   }

   @Test
   public void testTheReleaseOfLocksDoesNotMakeTheUpgradeWaitForItself() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // A pool that sets nothing back on a connection given back to it, and two nodes released one after the other
      DataSource pool = pool(dataSource, 3);
      ISPNLockUpgrade.LockReleaser save = nodes -> releaseAsASaveDoes(pool, nodes);
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, pool, pool, table, save, STALE_AFTER, POLL_INTERVAL, 1);

      Future<Boolean> upgraded = executor.submit(upgrade::run);

      assertTrue(upgraded.get(30, TimeUnit.SECONDS));
      assertEquals(List.of(List.of("node1"), List.of("node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAConnectionThatCannotBeSetInAutoCommitIsClosed() throws Exception
   {
      for (String failing : List.of("rollback", "setAutoCommit"))
      {
         SQLException refusal = new SQLException("The connection refuses " + failing);
         SQLException closing = new SQLException("The connection refuses to close");
         AtomicBoolean closed = new AtomicBoolean();
         Connection broken = proxy(Connection.class, connect(), (connection, method, args) -> {
            if (method.getName().equals("getAutoCommit"))
            {
               return false;
            }
            if (method.getName().equals(failing))
            {
               throw refusal;
            }
            if (method.getName().equals("close"))
            {
               closed.set(true);
               invoke(connection, method, args);
               throw closing;
            }
            // Neither call reaches the connection, which stays in autocommit
            return method.getName().equals("rollback") ? null : invoke(connection, method, args);
         });

         SQLException failure = assertThrows(SQLException.class, () -> ISPNLockTableHandler.inAutoCommit(broken));

         assertSame(refusal, failure);
         assertArrayEquals(new Throwable[]{closing}, failure.getSuppressed());
         assertTrue(closed.get());
      }
   }

   @Test
   public void testTheLocksRemovedAtStartAreRemoved() throws Exception
   {
      execute("CREATE TABLE " + lockTable + " (id VARCHAR(512) NOT NULL, data " + binaryType()
         + ", timestamp BIGINT NOT NULL, segment_id INTEGER NOT NULL, PRIMARY KEY (id))");
      execute("INSERT INTO " + lockTable + " (id, timestamp, segment_id) VALUES ('node2', 0, 0)");

      new ISPNLockTableHandler(workspace, dataSource, table).cleanLocks();

      assertEquals(0, count("SELECT COUNT(*) FROM " + lockTable));
   }

   @Test
   public void testOneNodeWinsTheRename() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      DataSource together = together("ALTER TABLE");
      List<Boolean> upgraded = runTogether(upgrade(together, STALE_AFTER), upgrade(together, STALE_AFTER));

      assertEquals(1, upgraded.stream().filter(Boolean::booleanValue).count());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testANodeStalledBeforeItsReservedRowDefersToTheNodeThatAddedIt() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // The node that renames the table stalls before its reserved row until another node took the claim table over
      DataSource stalled = onStatement("INSERT INTO " + claimTable, this::awaitAnotherNodesClaim);
      // The stalled node never takes the other's claim over, so that the node that added the reserved row is the one
      // that upgrades
      Future<Boolean> renaming = executor.submit(upgrade(stalled, STALE_AFTER)::run);
      long start = System.currentTimeMillis();
      while (!tableExists(claimTable) && System.currentTimeMillis() - start < 10000)
      {
         Thread.sleep(5);
      }
      // The other node waits for the reserved row no longer than the short delay before it adds it itself
      Future<Boolean> other = executor.submit(upgrade(dataSource, SHORT_STALE_AFTER)::run);

      boolean otherUpgraded = other.get(1, TimeUnit.MINUTES);
      boolean renamingUpgraded = renaming.get(1, TimeUnit.MINUTES);

      assertTrue(otherUpgraded);
      assertFalse(renamingUpgraded);
      assertFalse(tableExists(claimTable));
   }

   /**
    * Waits until another node added the reserved row to the claim table, or dropped it, for 30 seconds at most: the
    * stalled node's insert then always meets the other node's claim, never an empty claim table.
    */
   private void awaitAnotherNodesClaim()
   {
      long start = System.currentTimeMillis();
      try
      {
         while (System.currentTimeMillis() - start < 30000)
         {
            if (!tableExists(claimTable) || hasReservedRow())
            {
               return;
            }
            Thread.sleep(POLL_INTERVAL);
         }
      }
      catch (InterruptedException e)
      {
         Thread.currentThread().interrupt();
         throw new IllegalStateException("Interrupted while waiting for another node to take the claim over", e);
      }
      catch (SQLException e)
      {
         throw new IllegalStateException(e);
      }
      throw new IllegalStateException("No other node added the reserved row to " + claimTable
         + " nor dropped it within 30 seconds");
   }

   private boolean hasReservedRow() throws SQLException
   {
      try (Connection connection = connect();
           PreparedStatement select = connection.prepareStatement("SELECT COUNT(*) FROM " + claimTable + " WHERE "
              + table.idColumnName() + " = ?"))
      {
         select.setString(1, ISPNLockUpgrade.CLAIM_ID);
         try (ResultSet count = select.executeQuery())
         {
            return count.next() && count.getInt(1) > 0;
         }
      }
      catch (SQLException e)
      {
         // Dropped meanwhile
         if (!tableExists(claimTable))
         {
            return false;
         }
         throw e;
      }
   }

   @Test
   public void testANodeThatReadsNoRowInADroppedClaimTableDefers() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // Another node takes the claim table over before this node adds its reserved row, which is then refused
      DataSource refused = onStatement("INSERT INTO " + claimTable, () -> {
         try
         {
            claim(System.currentTimeMillis());
         }
         catch (SQLException e)
         {
            throw new IllegalStateException(e);
         }
      });

      assertFalse(upgrade(droppingTheClaimDuringItsRead(refused)).run());

      assertEquals(List.of(), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testARefusedReservedRowStopsTheUpgradeWhileTheClaimTableHasNoRow() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The reserved row is refused");
      DataSource failing = onPreparedStatement(dataSource, "INSERT INTO " + claimTable, (insert, method, args) -> {
         if (method.getName().equals("executeUpdate"))
         {
            throw refusal;
         }
         return invoke(insert, method, args);
      });

      Future<Boolean> upgraded = executor.submit(upgrade(failing)::run);

      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(30, TimeUnit.SECONDS));
      assertSame(refusal, failure.getCause().getCause());
      assertTrue(tableExists(claimTable));
      assertTrue(releases.isEmpty());
   }

   @Test
   public void testAWaitingNodeThatReadsNoRowInADroppedClaimTableGoesOn() throws Exception
   {
      // Another node renamed the old table and holds the claim, which it drops while this node reads its heartbeat
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
      // Asked to stop, the node would fail if it took the dropped claim table for a claim to wait for
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, droppingTheClaimDuringItsRead(dataSource), dataSource,
                                                    table, this::release, () -> true, STALE_AFTER, POLL_INTERVAL,
                                                    ISPNLockUpgrade.BATCH_SIZE);

      assertFalse(upgrade.run());

      assertEquals(List.of(), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testARenameBeforeTheReadOfTheCheckBeforeTheUpgradeDoesNotStopTheStart() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      assertWaitsForTheOtherNode(claimedBeforeTheRead(1));
   }

   @Test
   public void testARenameBeforeTheReadOfTheOldTableWaitsForTheOtherNode() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      assertWaitsForTheOtherNode(claimedBeforeTheRead(2));
   }

   @Test
   public void testARenameBetweenTheTwoLookupsWaitsForTheOtherNode() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      assertWaitsForTheOtherNode(claimedBetweenTheTwoLookups());
   }

   @Test
   public void testAReadThatFailsOnTheRenameAndMeetsTheNewStoreDoesNotStopTheStart() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean met = new AtomicBoolean();
      // Another node claims the upgrade before the read, then ends it and creates the new store under the same name
      // before this node looks the table up again
      DataSource meeting = intercepting("SELECT * FROM " + lockTable, (select, method, args) -> {
         if (!met.compareAndSet(false, true))
         {
            return invoke(select, method, args);
         }
         claimTheOldTable();
         try
         {
            return invoke(select, method, args);
         }
         finally
         {
            execute("DROP TABLE " + claimTable);
            createNewStoreLocking("node2", new AtomicBoolean());
         }
      });

      assertFalse(upgrade(meeting).run());

      assertTrue(met.get());
      assertEquals(List.of(), releases);
   }

   @Test
   public void testAFailedReadOfTheOldTableStopsTheStart() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The read of the old table is refused");
      DataSource failing = intercepting("SELECT * FROM " + lockTable, (select, method, args) -> {
         throw refusal;
      });

      RepositoryException failure = assertThrows(RepositoryException.class, () -> upgrade(failing).run());

      assertSame(refusal, failure.getCause());
      assertTrue(tableExists(lockTable));
      assertFalse(tableExists(claimTable));
      assertEquals(List.of(), releases);
   }

   @Test
   public void testAClaimTableDroppedByTheNodeThatTookItOverDoesNotStopTheStart() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean takenOver = new AtomicBoolean();
      // The node stalls before its drop long enough for another node to take the claim over and end the upgrade
      DataSource stalled = intercepting("DROP TABLE " + claimTable, (drop, method, args) -> {
         takenOver.set(upgrade(dataSource, 0L).run());
         return invoke(drop, method, args);
      });

      assertFalse(upgrade(stalled).run());

      assertTrue(takenOver.get());
      assertEquals(List.of(List.of("node1", "node2"), List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAFailedDropOfTheClaimTableStopsTheUpgrade() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The drop of the claim table is refused");
      DataSource failing = intercepting("DROP TABLE " + claimTable, (drop, method, args) -> {
         throw refusal;
      });

      Future<Boolean> upgraded = executor.submit(upgrade(failing)::run);

      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(30, TimeUnit.SECONDS));
      assertSame(refusal, failure.getCause().getCause());
      assertTrue(tableExists(claimTable));
      assertEquals(List.of(List.of("node1", "node2")), releases);
   }

   @Test
   public void testAFailedLookupAfterAFailedReadKeepsTheErrorOfTheRead() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The read of the old table is refused");
      AtomicBoolean refused = new AtomicBoolean();
      DataSource failing = failingMetadata(intercepting("SELECT * FROM " + lockTable, (select, method, args) -> {
         refused.set(true);
         throw refusal;
      }), refused);

      RepositoryException failure = assertThrows(RepositoryException.class, () -> upgrade(failing).run());

      assertSame(refusal, failure.getCause());
      assertEquals(1, refusal.getSuppressed().length);
   }

   @Test
   public void testAFailedLookupAfterAFailedDropKeepsTheErrorOfTheDrop() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The drop of the claim table is refused");
      AtomicBoolean refused = new AtomicBoolean();
      DataSource failing = failingMetadata(intercepting("DROP TABLE " + claimTable, (drop, method, args) -> {
         refused.set(true);
         throw refusal;
      }), refused);

      RepositoryException failure = assertThrows(RepositoryException.class, () -> upgrade(failing).run());

      assertSame(refusal, failure.getCause());
      assertEquals(1, refusal.getSuppressed().length);
      assertTrue(tableExists(claimTable));
   }

   @Test
   public void testANodeStalledUntilAnotherUpgradedTheStoreKeepsTheNewStore() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // The node stalls between its read of the old table and its rename, until another node upgraded that table and
      // created the new store under its name
      DataSource stalled = onStatement("ALTER TABLE " + lockTable, () -> {
         try
         {
            assertTrue(upgrade(dataSource).run());
            createNewStoreLocking("node2", new AtomicBoolean());
         }
         catch (RepositoryException e)
         {
            throw new IllegalStateException(e);
         }
      });

      assertFalse(upgrade(stalled).run());

      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertTheNewStoreIsKept();
   }

   @Test
   public void testANewStoreLeftUnderTheClaimNameGetsItsNameBack() throws Exception
   {
      // A node renamed the new store to the claim table and stopped there
      createNewStoreLocking("node2", new AtomicBoolean());
      rename(lockTable, claimTable);

      assertFalse(upgrade(dataSource).run());

      assertEquals(List.of(), releases);
      assertTheNewStoreIsKept();
   }

   @Test
   public void testANewStoreGivenItsNameBackByAnotherNodeDoesNotStopTheStart() throws Exception
   {
      createNewStoreLocking("node2", new AtomicBoolean());
      rename(lockTable, claimTable);
      // Another node gives the store its name back right before this one does
      DataSource late = onStatement("ALTER TABLE " + claimTable, () -> rename(claimTable, lockTable));

      assertFalse(upgrade(late).run());

      assertTheNewStoreIsKept();
   }

   @Test
   public void testANewStoreWhoseNameIsTakenAgainStopsTheStart() throws Exception
   {
      // The new store is under the claim name, and another node created its own store under its name meanwhile
      createNewStoreLocking("node2", new AtomicBoolean());
      rename(lockTable, claimTable);
      createNewStoreLocking("node1", new AtomicBoolean());

      Future<Boolean> upgraded = executor.submit(upgrade(dataSource)::run);

      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(30, TimeUnit.SECONDS));
      assertTrue(String.valueOf(failure.getCause()), failure.getCause() instanceof RepositoryException);
      // The error names the two tables and says what to do with them
      String message = failure.getCause().getMessage();
      assertTrue(message, message.contains("the table " + claimTable + " holds it"));
      assertTrue(message, message.contains("a table " + lockTable + " was created"));
      assertTrue(message, message.contains("Stop all the nodes of the cluster"));
      assertTrue(message, message.contains("has the column " + table.segmentColumnName() + " ("));
      assertTrue(tableExists(claimTable));
      assertTrue(tableExists(lockTable));
      assertEquals(List.of(), releases);
   }

   @Test
   public void testARenameBackThatIsRefusedStopsTheStartWithItsError() throws Exception
   {
      createNewStoreLocking("node2", new AtomicBoolean());
      rename(lockTable, claimTable);
      SQLException refusal = new SQLException("The rename is refused");
      DataSource refusing = intercepting("ALTER TABLE " + claimTable, (alter, method, args) -> {
         throw refusal;
      });

      RepositoryException failure = assertThrows(RepositoryException.class, () -> upgrade(refusing).run());

      assertSame(refusal, failure.getCause());
      // The name is free: the error does not ask for anything to be done with the tables
      assertFalse(failure.getMessage(), failure.getMessage().contains("Stop all the nodes"));
      assertTrue(tableExists(claimTable));
      assertFalse(tableExists(lockTable));
   }

   @Test
   public void testAHeartbeatThatCannotBeWrittenStopsTheStart() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      SQLException refusal = new SQLException("The heartbeat is refused");

      assertStopsWith(refusal, upgrade(refusingTheHeartbeat(refusal)));

      assertEquals(List.of(), releases);
      assertTrue(tableExists(claimTable));
   }

   @Test
   public void testATakeoverThatCannotBeWrittenStopsTheStart() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);
      SQLException refusal = new SQLException("The heartbeat is refused");

      assertStopsWith(refusal, upgrade(refusingTheHeartbeat(refusal)));

      assertEquals(List.of(), releases);
   }

   @Test
   public void testAHeartbeatThatFailsOnceIsWrittenAgain() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean failed = new AtomicBoolean();

      boolean upgraded = upgrade(onTheFirstHeartbeat(failed, () -> {
         throw new SQLException("The heartbeat fails once");
      })).run();

      assertTrue(upgraded);
      assertTrue(failed.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAHeartbeatWhoseConnectionIsLostIsWrittenOnAnotherOne() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean lost = new AtomicBoolean();

      boolean upgraded = upgrade(losingTheConnection(dataSource, "UPDATE " + claimTable, false, lost)).run();

      assertTrue(upgraded);
      assertTrue(lost.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAHeartbeatWrittenWhoseAnswerIsLostIsNotTakenForAnotherNodes() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean lost = new AtomicBoolean();
      // A node that took its own write for another node's claim would wait, and stop since it is asked to
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace,
         losingTheConnection(dataSource, "UPDATE " + claimTable, true, lost), dataSource, table, this::release,
         () -> true, STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      assertTrue(upgrade.run());

      assertTrue(lost.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAReservedRowAddedWhoseAnswerIsLostIsNotTakenForAnotherNodes() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean lost = new AtomicBoolean();
      // A node that took its own row for another node's claim would wait, and stop since it is asked to
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace,
         oneAtATime(losingTheConnection(dataSource, "INSERT INTO " + claimTable, true, lost)), dataSource, table,
         this::release, () -> true, STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      assertTrue(upgrade.run());

      assertTrue(lost.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAHeartbeatAnotherNodeWroteAtTheSameTimeIsNotThisNodes() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);
      AtomicBoolean met = new AtomicBoolean();
      AtomicLong written = new AtomicLong();
      // The first write of this node fails once another node has written the same heartbeat in the reserved row
      DataSource taken = onPreparedStatement(dataSource, "UPDATE " + claimTable, (update, method, args) -> {
         if (method.getName().equals("setLong") && args[0].equals(2))
         {
            written.set((Long) args[1]);
         }
         if (method.getName().equals("executeUpdate") && met.compareAndSet(false, true))
         {
            heartbeat(written.get());
            throw new SQLException("The heartbeat fails once");
         }
         return invoke(update, method, args);
      });
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, taken, dataSource, table, this::release, () -> true,
         STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      RepositoryException failure = assertThrows(RepositoryException.class, upgrade::run);

      assertTrue(failure.getMessage(), failure.getMessage().contains("stopped"));
      assertEquals(List.of(), releases);
   }

   @Test
   public void testAReadOfTheHeartbeatWhoseConnectionIsLostIsMadeOnAnotherOne() throws Exception
   {
      // Another node holds the claim: this one waits, then takes it over once its heartbeat gets stale
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis());
      AtomicBoolean lost = new AtomicBoolean();
      DataSource losing = losingTheConnection(oneAtATime(dataSource),
         "SELECT " + table.timestampColumnName() + " FROM " + claimTable, false, lost);

      assertTrue(upgrade(losing).run());

      assertTrue(lost.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
   }

   @Test
   public void testAHeartbeatThatCannotBeReadStopsTheStart() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis());
      SQLException refusal = new SQLException("The read of the heartbeat is refused");
      DataSource refusing = onPreparedStatement(dataSource,
         "SELECT " + table.timestampColumnName() + " FROM " + claimTable, (select, method, args) -> {
            if (method.getName().equals("executeQuery"))
            {
               throw refusal;
            }
            return invoke(select, method, args);
         });

      assertStopsWith(refusal, upgrade(refusing, STALE_AFTER));
      assertEquals(List.of(), releases);
   }

   @Test
   public void testAReadOfTheOldTableWhoseConnectionIsLostIsMadeOnAnotherOne() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean lost = new AtomicBoolean();
      DataSource losing = losingTheConnection(oneAtATime(dataSource), "SELECT * FROM " + lockTable, false, lost);

      assertTrue(upgrade(losing).run());

      assertTrue(lost.get());
      assertEquals(List.of(List.of("node1", "node2")), releases);
   }

   /**
    * The data source, on which a connection is lost at the first execution of a statement that starts with the given
    * text, once the database ran it when asked: nothing but its close answers on that connection any more.
    */
   private static DataSource losingTheConnection(DataSource source, String statement, boolean applied,
                                                 AtomicBoolean lost)
   {
      return proxy(DataSource.class, source, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         AtomicBoolean broken = new AtomicBoolean();
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            if (broken.get() && !connectionMethod.getName().matches("close|isClosed"))
            {
               throw new SQLException("The connection is lost");
            }
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            // A prepared statement names its text when it is prepared, a plain one when it runs
            String prepared = connectionMethod.getName().equals("prepareStatement") ? (String) connectionArgs[0] : null;
            if (prepared == null && !connectionMethod.getName().equals("createStatement"))
            {
               return connectionResult;
            }
            Handler<Statement> execution = (run, runMethod, runArgs) -> {
               String sql = runArgs == null ? prepared : String.valueOf(runArgs[0]);
               if (!runMethod.getName().startsWith("execute") || !sql.startsWith(statement)
                  || !lost.compareAndSet(false, true))
               {
                  return invoke(run, runMethod, runArgs);
               }
               if (applied)
               {
                  invoke(run, runMethod, runArgs);
               }
               broken.set(true);
               throw new SQLException("The connection is lost");
            };
            if (prepared == null)
            {
               return proxy(Statement.class, (Statement) connectionResult, execution);
            }
            return proxy(PreparedStatement.class, (PreparedStatement) connectionResult, execution::invoke);
         });
      });
   }

   @Test
   public void testAHeartbeatThatFindsTheClaimTableDroppedDefers() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean dropped = new AtomicBoolean();

      // Another node ends the upgrade right before the heartbeat of this one
      boolean upgraded = upgrade(onTheFirstHeartbeat(dropped, () -> execute("DROP TABLE " + claimTable))).run();

      assertFalse(upgraded);
      assertTrue(dropped.get());
      assertEquals(List.of(), releases);
   }

   @Test
   public void testAHeartbeatThatFailsWhenAnotherNodeTookTheClaimDefers() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // Another node takes the claim over right before the heartbeat of this one, which fails: written again, it finds
      // the claim taken, and this node waits for the other one until it is stopped
      DataSource taken = onTheFirstHeartbeat(new AtomicBoolean(), () -> {
         heartbeat(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
         throw new SQLException("The heartbeat fails once");
      });
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, taken, dataSource, table, this::release, () -> true,
         STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      RepositoryException failure = assertThrows(RepositoryException.class, upgrade::run);

      assertTrue(failure.getMessage(), failure.getMessage().contains("stopped"));
      assertEquals(List.of(), releases);
      assertTrue(tableExists(claimTable));
   }

   @Test
   public void testAStopRequestEndsRepeatedTakeovers() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);
      AtomicInteger takeovers = new AtomicInteger();
      // Each takeover writes no row, while the claim stays stale
      DataSource refused = onPreparedStatement(dataSource, "UPDATE " + claimTable, (update, method, args) -> {
         if (!method.getName().equals("executeUpdate"))
         {
            return invoke(update, method, args);
         }
         takeovers.incrementAndGet();
         return 0;
      });
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, refused, dataSource, table, this::release,
         () -> takeovers.get() >= 3, STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      Future<Boolean> upgraded = executor.submit(upgrade::run);

      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(10, TimeUnit.SECONDS));
      assertTrue(failure.getCause().getMessage(), failure.getCause().getMessage().contains("stopped"));
      assertEquals(3, takeovers.get());
      assertEquals(List.of(), releases);
   }

   private void assertStopsWith(SQLException refusal, ISPNLockUpgrade upgrade)
   {
      Future<Boolean> upgraded = executor.submit(upgrade::run);

      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(30, TimeUnit.SECONDS));
      assertSame(refusal, failure.getCause().getCause());
   }

   /**
    * The data source, on which each write of the heartbeat fails.
    */
   private DataSource refusingTheHeartbeat(SQLException refusal)
   {
      return onPreparedStatement(dataSource, "UPDATE " + claimTable, (update, method, args) -> {
         if (!method.getName().equals("executeUpdate"))
         {
            return invoke(update, method, args);
         }
         throw refusal;
      });
   }

   private interface Step
   {
      void run() throws SQLException;
   }

   /**
    * The data source, on which the step runs right before the first write of the heartbeat.
    */
   private DataSource onTheFirstHeartbeat(AtomicBoolean run, Step step)
   {
      return onPreparedStatement(dataSource, "UPDATE " + claimTable, (update, method, args) -> {
         if (method.getName().equals("executeUpdate") && run.compareAndSet(false, true))
         {
            step.run();
         }
         return invoke(update, method, args);
      });
   }

   @Test
   public void testATableCheckThatGetsNoConnectionSaysSo() throws Exception
   {
      createNewStoreLocking("node2", new AtomicBoolean());
      SQLException refusal = new SQLException("No connection is left");
      AtomicInteger taken = new AtomicInteger();
      // The name of the table takes the first connection, the lookup the second one
      DataSource one = proxy(DataSource.class, dataSource, (target, method, args) -> {
         if (method.getName().equals("getConnection") && taken.incrementAndGet() > 1)
         {
            throw refusal;
         }
         return invoke(target, method, args);
      });
      ISPNLockTableHandler handler = new ISPNLockTableHandler(workspace, one, table);

      assertSame(refusal, assertThrows(SQLException.class, handler::tableExists));
   }

   @Test
   public void testATableCheckWhoseLookUpFailsSaysSo() throws Exception
   {
      createNewStoreLocking("node2", new AtomicBoolean());
      SQLException refusal = new SQLException("The lookup of the table is refused");
      // Both ways of looking a table up fail, on a connection that stays open: its metadata and a query
      DataSource failing = proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (connectionMethod.getName().equals("createStatement"))
            {
               return proxy(Statement.class, (Statement) connectionResult, (sql, sqlMethod, sqlArgs) -> {
                  if (sqlMethod.getName().startsWith("execute"))
                  {
                     throw refusal;
                  }
                  return invoke(sql, sqlMethod, sqlArgs);
               });
            }
            if (!connectionMethod.getName().equals("getMetaData"))
            {
               return connectionResult;
            }
            return proxy(DatabaseMetaData.class, (DatabaseMetaData) connectionResult, (metaData, read, readArgs) -> {
               if (read.getName().equals("getTables"))
               {
                  throw refusal;
               }
               return invoke(metaData, read, readArgs);
            });
         });
      });
      ISPNLockTableHandler handler = new ISPNLockTableHandler(workspace, failing, table);

      assertSame(refusal, assertThrows(SQLException.class, handler::tableExists));
   }

   @Test
   public void testTheUpgradeHoldsOneConnectionAtATime() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      DataSource one = oneAtATime(dataSource);

      boolean upgraded = new ISPNLockUpgrade(workspace, one, one, table, nodes -> {
         releases.add(List.copyOf(nodes));
         // A node already started creates the new store, which the next batch reads
         createNewStoreLocking("node2", new AtomicBoolean());
         return nodes.size();
      }, STALE_AFTER, POLL_INTERVAL, 1).run();

      assertTrue(upgraded);
      assertEquals(List.of(List.of("node1")), releases);
   }

   @Test
   public void testATakeoverHoldsOneConnectionAtATime() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);
      DataSource one = oneAtATime(dataSource);

      assertTrue(new ISPNLockUpgrade(workspace, one, one, table, this::release, STALE_AFTER, POLL_INTERVAL).run());

      assertEquals(List.of(List.of("node1", "node2")), releases);
   }

   @Test
   public void testTheLockTableHandlerHoldsOneConnectionAtATime() throws Exception
   {
      createNewStoreLocking("node2", new AtomicBoolean());
      ISPNLockTableHandler handler = new ISPNLockTableHandler(workspace, oneAtATime(dataSource), table);

      assertTrue(handler.tableExists());
      assertEquals(Set.of("node2"), handler.getLockedNodesIds());
      handler.removeLockedNode("node2");
      handler.cleanLocks();

      assertEquals(0, count("SELECT COUNT(*) FROM " + lockTable));
   }

   private void assertTheNewStoreIsKept() throws SQLException
   {
      assertFalse(tableExists(claimTable));
      assertEquals(1, count("SELECT COUNT(*) FROM " + lockTable + " WHERE id = 'node2' AND segment_id = 0"));
   }

   private void rename(String name, String newName)
   {
      try
      {
         execute("ALTER TABLE " + name + " RENAME TO " + newName);
      }
      catch (SQLException e)
      {
         throw new IllegalStateException(e);
      }
   }

   /**
    * The data source, which, once the flag is set, fails each read of the database metadata.
    */
   private static DataSource failingMetadata(DataSource source, AtomicBoolean active)
   {
      return proxy(DataSource.class, source, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            if (active.get() && connectionMethod.getName().equals("getMetaData"))
            {
               throw new SQLException("The database metadata cannot be read");
            }
            return invoke(connection, connectionMethod, connectionArgs);
         });
      });
   }

   /**
    * The data source, which, as a pool of one, has no connection to give while one is held.
    */
   private static DataSource oneAtATime(DataSource source)
   {
      AtomicBoolean held = new AtomicBoolean();
      return proxy(DataSource.class, source, (target, method, args) -> {
         if (!method.getName().equals("getConnection"))
         {
            return invoke(target, method, args);
         }
         if (!held.compareAndSet(false, true))
         {
            throw new SQLException("A connection is held already");
         }
         return proxy(Connection.class, (Connection) invoke(target, method, args),
            (connection, connectionMethod, connectionArgs) -> {
               if (connectionMethod.getName().equals("close") && !connection.isClosed())
               {
                  held.set(false);
               }
               return invoke(connection, connectionMethod, connectionArgs);
            });
      });
   }

   /**
    * Runs a node on the data source, another node claiming the upgrade at some point of its run: the node waits for
    * that upgrade, which the other node ends once this one waits, and then starts without upgrading anything.
    */
   private void assertWaitsForTheOtherNode(DataSource lockDataSource) throws Exception
   {
      AtomicInteger waits = new AtomicInteger();
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, lockDataSource, dataSource, table, this::release, () -> {
         if (waits.getAndIncrement() == 0)
         {
            endTheOtherNodesUpgrade();
         }
         return false;
      }, STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      Future<Boolean> upgraded = executor.submit(upgrade::run);

      assertFalse(upgraded.get(30, TimeUnit.SECONDS));
      assertEquals("The node starts only once the other node ended the upgrade", 1, waits.get());
      assertEquals(List.of(), releases);
      assertFalse(tableExists(claimTable));
   }

   /**
    * Another node claims the upgrade: it renames the old table to the claim table and adds its reserved row.
    */
   private void claimTheOldTable()
   {
      try
      {
         execute("ALTER TABLE " + lockTable + " RENAME TO " + claimTable);
         claim(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
      }
      catch (SQLException e)
      {
         throw new IllegalStateException(e);
      }
   }

   private void endTheOtherNodesUpgrade()
   {
      try
      {
         execute("DROP TABLE " + claimTable);
      }
      catch (SQLException e)
      {
         throw new IllegalStateException(e);
      }
   }

   /**
    * The data source, on which another node claims the upgrade right before the read of the old table of the given
    * rank.
    */
   private DataSource claimedBeforeTheRead(int rank)
   {
      AtomicInteger reads = new AtomicInteger();
      return intercepting("SELECT * FROM " + lockTable, (select, method, args) -> {
         if (reads.incrementAndGet() == rank)
         {
            claimTheOldTable();
         }
         return invoke(select, method, args);
      });
   }

   /**
    * The data source, on which another node claims the upgrade after a node looked the claim table up and right before
    * it looks the old table up.
    */
   private DataSource claimedBetweenTheTwoLookups()
   {
      AtomicBoolean claimLookedUp = new AtomicBoolean();
      AtomicBoolean claimed = new AtomicBoolean();
      return proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("getMetaData"))
            {
               return connectionResult;
            }
            return proxy(DatabaseMetaData.class, (DatabaseMetaData) connectionResult,
               (metaData, metaDataMethod, metaDataArgs) -> {
                  if (metaDataMethod.getName().equals("getTables"))
                  {
                     String lookedUp = ((String) metaDataArgs[2]).replace(metaData.getSearchStringEscape(), "");
                     if (claimTable.substring(1, claimTable.length() - 1).equalsIgnoreCase(lookedUp))
                     {
                        claimLookedUp.set(true);
                     }
                     else if (lockTable.substring(1, lockTable.length() - 1).equalsIgnoreCase(lookedUp)
                        && claimLookedUp.get() && claimed.compareAndSet(false, true))
                     {
                        claimTheOldTable();
                     }
                  }
                  return invoke(metaData, metaDataMethod, metaDataArgs);
               });
         });
      });
   }

   /**
    * The data source, whose statements that start with the given text are executed through the handler.
    */
   private DataSource intercepting(String statement, Handler<Statement> handler)
   {
      return proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("createStatement"))
            {
               return connectionResult;
            }
            return proxy(Statement.class, (Statement) connectionResult, (sql, sqlMethod, sqlArgs) -> {
               if (sqlMethod.getName().startsWith("execute") && sqlArgs != null
                  && ((String) sqlArgs[0]).startsWith(statement))
               {
                  return handler.invoke(sql, sqlMethod, sqlArgs);
               }
               return invoke(sql, sqlMethod, sqlArgs);
            });
         });
      });
   }

   @Test
   public void testOneNodeTakesAStaleClaimOver() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);

      DataSource together = together("UPDATE");
      List<Boolean> upgraded = runTogether(upgrade(together, STALE_AFTER), upgrade(together, STALE_AFTER));

      assertEquals(1, upgraded.stream().filter(Boolean::booleanValue).count());
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testClaimLeftWithoutItsRowIsTakenAfterTheBound() throws Exception
   {
      execute("CREATE TABLE " + claimTable + legacyTable);

      long start = System.currentTimeMillis();
      assertTrue(upgrade(dataSource).run());

      assertTrue(System.currentTimeMillis() - start >= SHORT_STALE_AFTER);
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testClaimIsAwaitedBeforeTheOldTableIsRenamed() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));

      AtomicInteger renames = new AtomicInteger();
      DataSource counted = onStatement("ALTER TABLE", renames::incrementAndGet);
      Future<Boolean> upgraded = executor.submit(() -> upgrade(counted).run());
      Thread.sleep(3 * SHORT_STALE_AFTER);
      assertFalse(upgraded.isDone());
      assertTrue(releases.isEmpty());
      assertEquals("No rename while the claim is held", 0, renames.get());

      execute("DROP TABLE " + claimTable);
      assertTrue(upgraded.get(1, TimeUnit.MINUTES));
      assertEquals(List.of(List.of("node1", "node2")), releases);
      assertEquals(1, renames.get());
   }

   @Test
   public void testANodeThatStopsWhileTheClaimIsHeldStopsWaiting() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
      AtomicBoolean stopped = new AtomicBoolean();
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, dataSource, dataSource, table, this::release, stopped::get,
                                                    STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);
      Future<Boolean> upgraded = executor.submit(upgrade::run);
      Thread.sleep(3 * SHORT_STALE_AFTER);
      assertFalse(upgraded.isDone());

      stopped.set(true);

      // The node stops waiting at its next poll, and the claim stays with the node that holds it
      ExecutionException failure = assertThrows(ExecutionException.class, () -> upgraded.get(5, TimeUnit.SECONDS));
      assertTrue(String.valueOf(failure.getCause()), failure.getCause() instanceof javax.jcr.RepositoryException);
      assertTrue(tableExists(claimTable));
      assertTrue(releases.isEmpty());
   }

   @Test
   public void testClaimerReplacedByAnotherNodeStops() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      boolean upgraded = upgrade(dataSource, nodes -> {
         releases.add(List.copyOf(nodes));
         // Another node takes the claim over meanwhile, then ends the upgrade
         heartbeat(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
         executor.submit(() -> {
            Thread.sleep(3 * SHORT_STALE_AFTER);
            execute("DROP TABLE " + claimTable);
            return null;
         });
         return nodes.size();
      }).run();

      assertFalse(upgraded);
      assertEquals(1, releases.size());
   }

   @Test
   public void testANodeLockedInTheNewStoreDuringTheUpgradeKeepsItsLock() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      boolean upgraded = new ISPNLockUpgrade(workspace, dataSource, dataSource, table, nodes -> {
         releases.add(List.copyOf(nodes));
         if (releases.size() > 1)
         {
            return nodes.size();
         }
         try
         {
            // A node already started creates the new store, with its segment column, and locks node2 before its
            // batch
            execute("CREATE TABLE " + lockTable + " (id VARCHAR(512) NOT NULL, data " + binaryType()
               + ", timestamp BIGINT NOT NULL, segment_id INTEGER NOT NULL, PRIMARY KEY (id))");
            execute("INSERT INTO " + lockTable + " (id, timestamp, segment_id) VALUES ('node2', 0, 0)");
         }
         catch (SQLException e)
         {
            throw new javax.jcr.RepositoryException(e);
         }
         return nodes.size();
      }, STALE_AFTER, POLL_INTERVAL, 1).run();

      assertTrue(upgraded);
      assertEquals(List.of(List.of("node1")), releases);
   }

   @Test
   public void testAFailedReadOfTheNewStoreStopsTheUpgradeAndKeepsItsClaim() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);

      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, dataSource, dataSource, table, nodes -> {
         releases.add(List.copyOf(nodes));
         try
         {
            // The new store cannot be read from the next batch on
            execute("CREATE TABLE " + lockTable + " (lock_key VARCHAR(512), segment_id INTEGER NOT NULL)");
            execute("INSERT INTO " + lockTable + " VALUES ('node2', 0)");
         }
         catch (SQLException e)
         {
            throw new javax.jcr.RepositoryException(e);
         }
         return nodes.size();
      }, STALE_AFTER, POLL_INTERVAL, 1);

      assertThrows(javax.jcr.RepositoryException.class, upgrade::run);
      assertEquals(List.of(List.of("node1")), releases);
      assertTrue(tableExists(claimTable));
   }

   @Test
   public void testANewStoreWhoseExistenceQueryFailsKeepsItsLocks() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean created = new AtomicBoolean();
      // Once the new store exists, a query that counts its rows fails, as a query an existence check runs may
      DataSource failing = failing(created, lockTable, false);

      boolean upgraded = new ISPNLockUpgrade(workspace, failing, dataSource, table, nodes -> {
         releases.add(List.copyOf(nodes));
         createNewStoreLocking("node2", created);
         return nodes.size();
      }, STALE_AFTER, POLL_INTERVAL, 1).run();

      assertTrue(upgraded);
      assertEquals(List.of(List.of("node1")), releases);
   }

   @Test
   public void testAFailedLookupOfTheNewStoreStopsTheUpgradeAndKeepsItsClaim() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      AtomicBoolean created = new AtomicBoolean();
      // Once the new store exists, the database metadata cannot be read
      DataSource failing = failing(created, lockTable, true);

      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, failing, dataSource, table, nodes -> {
         releases.add(List.copyOf(nodes));
         createNewStoreLocking("node2", created);
         return nodes.size();
      }, STALE_AFTER, POLL_INTERVAL, 1);

      assertThrows(javax.jcr.RepositoryException.class, upgrade::run);
      assertEquals(List.of(List.of("node1")), releases);
      assertTrue(tableExists(claimTable));
   }

   @Test
   public void testAWaitingNodeWhoseClaimQueryFailsKeepsWaiting() throws Exception
   {
      // Another node renamed the old table and holds the claim
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1));
      // A query that counts the claim table's rows fails, as a query an existence check runs may
      DataSource failing = failing(new AtomicBoolean(true), claimTable, false);

      // The node waits for the claim, and stops waiting since it is asked to stop, instead of starting its lock store
      ISPNLockUpgrade upgrade = new ISPNLockUpgrade(workspace, failing, dataSource, table, this::release, () -> true,
                                                    STALE_AFTER, POLL_INTERVAL, ISPNLockUpgrade.BATCH_SIZE);

      assertThrows(javax.jcr.RepositoryException.class, upgrade::run);
      assertTrue(tableExists(claimTable));
      assertTrue(releases.isEmpty());
   }

   /**
    * Creates the new store, with its segment column, as a node already started does, and locks the given node in it.
    */
   private void createNewStoreLocking(String node, AtomicBoolean created) throws javax.jcr.RepositoryException
   {
      try
      {
         execute("CREATE TABLE " + lockTable + " (id VARCHAR(512) NOT NULL, data " + binaryType()
            + ", timestamp BIGINT NOT NULL, segment_id INTEGER NOT NULL, PRIMARY KEY (id))");
         execute("INSERT INTO " + lockTable + " (id, timestamp, segment_id) VALUES ('" + node + "', 0, 0)");
         created.set(true);
      }
      catch (SQLException e)
      {
         throw new javax.jcr.RepositoryException(e);
      }
   }

   /**
    * The data source, which, once the flag is set, fails each query that counts the rows of the given table, in each
    * form the existence check of {@link org.exoplatform.services.database.utils.JDBCUtils} sends it (a plain count, or a
    * count of a subquery limited to one row on the other engines), and, when asked, each read of the database metadata.
    */
   private DataSource failing(AtomicBoolean active, String countedTable, boolean failMetadata)
   {
      String table = countedTable.toLowerCase(Locale.ROOT);
      return proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            if (active.get() && failMetadata && connectionMethod.getName().equals("getMetaData"))
            {
               throw new SQLException("The database metadata cannot be read");
            }
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("createStatement"))
            {
               return connectionResult;
            }
            return proxy(Statement.class, (Statement) connectionResult, (sql, sqlMethod, sqlArgs) -> {
               if (active.get() && sqlMethod.getName().startsWith("execute") && sqlArgs != null
                  && isCount(((String) sqlArgs[0]).toLowerCase(Locale.ROOT), table))
               {
                  throw new SQLException("The rows of " + countedTable + " cannot be counted");
               }
               return invoke(sql, sqlMethod, sqlArgs);
            });
         });
      });
   }

   @Test
   public void testANewStoreOfAnotherSchemaIsNotThisWorkspaces() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      // Another platform on the same database has upgraded its own lock store, which locks node2: Infinispan, which
      // looks its table up in every schema, would take it for this workspace's once the old table is renamed
      createTheNewStoreOfAnotherSchema();

      RepositoryException e = assertThrows(RepositoryException.class, () -> upgrade(dataSource).run());

      assertTrue(e.getMessage(), e.getMessage().contains("nullDatabaseMeansCurrent=true"));
      // A new prefix would leave the old table's locks behind
      assertTrue(e.getMessage(), e.getMessage().contains("database of its own"));
      assertTrue(e.getMessage(), e.getMessage().toUpperCase(Locale.ROOT).contains(OTHER_SCHEMA.toUpperCase(Locale.ROOT)));
      // Nothing is claimed nor released
      assertEquals(List.of(), releases);
      assertTrue(tableExists(lockTable));
      assertFalse(tableExists(claimTable));
   }

   @Test
   public void testAWorkspaceWithoutLockStoreDoesNotStartWhenInfinispanWouldTakeAnotherSchemasOne() throws Exception
   {
      createTheNewStoreOfAnotherSchema();

      RepositoryException e = assertThrows(RepositoryException.class, () -> upgrade(dataSource).run());

      assertTrue(e.getMessage(), e.getMessage().contains("prefix that no other schema"));
   }

   @Test
   public void testAWorkspaceWithItsOwnLockStoreStartsBesideAnotherSchemasOne() throws Exception
   {
      execute("CREATE TABLE " + lockTable + " (id VARCHAR(512) NOT NULL, data " + binaryType()
         + ", timestamp BIGINT NOT NULL, segment_id INTEGER NOT NULL, PRIMARY KEY (id))");
      createTheNewStoreOfAnotherSchema();

      assertFalse(upgrade(dataSource).run());

      assertEquals(List.of(), releases);
   }

   protected void createTheNewStoreOfAnotherSchema() throws SQLException
   {
      execute("CREATE SCHEMA " + OTHER_SCHEMA);
      execute("CREATE TABLE " + OTHER_SCHEMA + "." + lockTable + " (id VARCHAR(512) NOT NULL, data " + binaryType()
         + ", timestamp BIGINT NOT NULL, segment_id INTEGER NOT NULL, PRIMARY KEY (id))");
      execute("INSERT INTO " + OTHER_SCHEMA + "." + lockTable + " (id, timestamp, segment_id) VALUES ('node2', 0, 0)");
   }

   @Test
   public void testOldTableLeftBesideAStaleClaimIsUpgradedToo() throws Exception
   {
      execute("CREATE TABLE " + lockTable + legacyTable);
      execute("CREATE TABLE " + claimTable + legacyTable);
      claim(System.currentTimeMillis() - STALE_AFTER);

      assertTrue(upgrade(dataSource).run());

      assertEquals(List.of(List.of("node1", "node2"), List.of("node1", "node2")), releases);
      assertFalse(tableExists(lockTable));
      assertFalse(tableExists(claimTable));
   }

   protected ISPNLockUpgrade upgrade(DataSource lockDataSource)
   {
      return upgrade(lockDataSource, this::release);
   }

   private ISPNLockUpgrade upgrade(DataSource lockDataSource, ISPNLockUpgrade.LockReleaser releaser)
   {
      return new ISPNLockUpgrade(workspace, lockDataSource, dataSource, table, releaser, SHORT_STALE_AFTER,
                                 POLL_INTERVAL);
   }

   private ISPNLockUpgrade upgrade(DataSource lockDataSource, long staleAfter)
   {
      return new ISPNLockUpgrade(workspace, lockDataSource, dataSource, table, this::release, staleAfter, POLL_INTERVAL);
   }

   private int release(List<String> nodes)
   {
      releases.add(nodes.stream().sorted().toList());
      return nodes.size();
   }


   /**
    * Releases the locks as a save of the items does: on a connection of the pool, with autocommit off and then a
    * commit, which is given back to the pool as it is.
    */
   private int releaseAsASaveDoes(DataSource pool, List<String> nodes) throws RepositoryException
   {
      try (Connection connection = pool.getConnection())
      {
         connection.setAutoCommit(false);
         try (Statement statement = connection.createStatement())
         {
            for (String node : nodes)
            {
               statement.executeUpdate("DELETE FROM JCR_SITEM WHERE PARENT_ID = 'ws" + node + "'");
            }
         }
         connection.commit();
      }
      catch (SQLException e)
      {
         throw new RepositoryException(e);
      }
      return release(nodes);
   }

   /**
    * A pool of the given size on the data source, which hands out the connection given back the longest ago and sets
    * nothing back on it.
    */
   private static DataSource pool(DataSource source, int size) throws SQLException
   {
      BlockingQueue<Connection> idle = new LinkedBlockingQueue<>();
      for (int i = 0; i < size; i++)
      {
         idle.add(source.getConnection());
      }
      return proxy(DataSource.class, source, (target, method, args) -> {
         if (!method.getName().equals("getConnection"))
         {
            return invoke(target, method, args);
         }
         AtomicBoolean taken = new AtomicBoolean(true);
         return proxy(Connection.class, idle.remove(), (connection, connectionMethod, connectionArgs) -> {
            if (connectionMethod.getName().equals("close"))
            {
               if (taken.compareAndSet(true, false))
               {
                  idle.add(connection);
               }
               return null;
            }
            if (connectionMethod.getName().equals("isClosed"))
            {
               return !taken.get();
            }
            return invoke(connection, connectionMethod, connectionArgs);
         });
      });
   }

   private static boolean isCount(String sql, String table)
   {
      return sql.startsWith("select count(*)") && sql.matches("(?s).* from " + Pattern.quote(table) + "([ )].*)?");
   }

   /**
    * The data source, whose first two statements that start with the given text are held until both are sent: two
    * nodes that read the same state before either one acts on it.
    */
   private DataSource together(String statement)
   {
      CyclicBarrier barrier = new CyclicBarrier(2);
      AtomicInteger held = new AtomicInteger();
      Runnable await = () -> {
         if (held.getAndIncrement() < 2)
         {
            try
            {
               barrier.await(10, TimeUnit.SECONDS);
            }
            catch (Exception e)
            {
               throw new IllegalStateException("The other node did not send " + statement, e);
            }
         }
      };
      return onStatement(statement, await);
   }

   /**
    * The data source, which runs the given action before each statement that starts with the given text.
    */
   private DataSource onStatement(String statement, Runnable action)
   {
      return proxy(DataSource.class, dataSource, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            if (connectionMethod.getName().equals("prepareStatement")
               && ((String) connectionArgs[0]).startsWith(statement))
            {
               action.run();
            }
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("createStatement"))
            {
               return connectionResult;
            }
            return proxy(Statement.class, (Statement) connectionResult, (sql, sqlMethod, sqlArgs) -> {
               if (sqlMethod.getName().startsWith("execute") && sqlArgs != null
                  && ((String) sqlArgs[0]).startsWith(statement))
               {
                  action.run();
               }
               return invoke(sql, sqlMethod, sqlArgs);
            });
         });
      });
   }

   /**
    * The data source, whose prepared statements that start with the given text are run through the handler.
    */
   private static DataSource onPreparedStatement(DataSource source, String statement,
                                                 Handler<PreparedStatement> handler)
   {
      return proxy(DataSource.class, source, (target, method, args) -> {
         Object result = invoke(target, method, args);
         if (!method.getName().equals("getConnection"))
         {
            return result;
         }
         return proxy(Connection.class, (Connection) result, (connection, connectionMethod, connectionArgs) -> {
            Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
            if (!connectionMethod.getName().equals("prepareStatement")
               || !((String) connectionArgs[0]).startsWith(statement))
            {
               return connectionResult;
            }
            return proxy(PreparedStatement.class, (PreparedStatement) connectionResult, handler);
         });
      });
   }

   /**
    * The data source, on which the claim table is dropped while a node reads its reserved row, and that read answers
    * no row, as HSQLDB can: the row is removed just before the read, and the table dropped just after it.
    */
   private DataSource droppingTheClaimDuringItsRead(DataSource source)
   {
      return onPreparedStatement(source, "SELECT " + table.timestampColumnName() + " FROM " + claimTable,
                                 (select, method, args) -> {
                                    if (!method.getName().equals("executeQuery"))
                                    {
                                       return invoke(select, method, args);
                                    }
                                    execute("DELETE FROM " + claimTable);
                                    Object row = invoke(select, method, args);
                                    execute("DROP TABLE " + claimTable);
                                    return row;
                                 });
   }

   private interface Handler<T>
   {
      Object invoke(T target, Method method, Object[] args) throws Throwable;
   }

   private static <T> T proxy(Class<T> type, T target, Handler<T> handler)
   {
      InvocationHandler invocation = (proxy, method, args) -> handler.invoke(target, method, args);
      return type.cast(Proxy.newProxyInstance(TestISPNLockUpgradeClaim.class.getClassLoader(), new Class<?>[]{type},
         invocation));
   }

   private static Object invoke(Object target, Method method, Object[] args) throws Throwable
   {
      try
      {
         return method.invoke(target, args);
      }
      catch (InvocationTargetException e)
      {
         throw e.getCause();
      }
   }

   private List<Boolean> runTogether(ISPNLockUpgrade first, ISPNLockUpgrade second) throws Exception
   {
      List<Future<Boolean>> runs =
         executor.invokeAll(List.<Callable<Boolean>>of(first::run, second::run), 1, TimeUnit.MINUTES);
      List<Boolean> upgraded = new ArrayList<>();
      ExecutionException failure = null;
      for (Future<Boolean> run : runs)
      {
         try
         {
            upgraded.add(run.get());
         }
         catch (ExecutionException e)
         {
            // The failure of one node can be the consequence of the other's: each one is reported
            if (failure == null)
            {
               failure = e;
            }
            else
            {
               failure.addSuppressed(e.getCause());
            }
         }
      }
      if (failure != null)
      {
         throw failure;
      }
      return upgraded;
   }

   /**
    * A connection of the test itself, in autocommit whatever the data source hands out.
    */
   private Connection connect() throws SQLException
   {
      Connection connection = dataSource.getConnection();
      connection.setAutoCommit(true);
      return connection;
   }

   private long count(String sql) throws SQLException
   {
      try (Connection connection = connect();
           Statement statement = connection.createStatement();
           ResultSet count = statement.executeQuery(sql))
      {
         count.next();
         return count.getLong(1);
      }
   }

   private void claim(long heartbeat) throws SQLException
   {
      try (Connection connection = connect();
           PreparedStatement insert = connection.prepareStatement("INSERT INTO " + claimTable
              + " (id, data, timestamp) VALUES (?, ?, ?)"))
      {
         insert.setString(1, ISPNLockUpgrade.CLAIM_ID);
         insert.setBytes(2, new byte[]{0});
         insert.setLong(3, heartbeat);
         insert.executeUpdate();
      }
   }

   private void heartbeat(long heartbeat)
   {
      try (Connection connection = connect();
           PreparedStatement update = connection.prepareStatement("UPDATE " + claimTable
              + " SET timestamp = ? WHERE id = ?"))
      {
         update.setLong(1, heartbeat);
         update.setString(2, ISPNLockUpgrade.CLAIM_ID);
         assertEquals(1, update.executeUpdate());
      }
      catch (SQLException e)
      {
         throw new IllegalStateException(e);
      }
   }

   protected boolean tableExists(String name) throws SQLException
   {
      try (Connection connection = connect())
      {
         return JDBCUtils.tableExists(name, connection);
      }
   }

   protected void execute(String sql) throws SQLException
   {
      try (Connection connection = connect(); Statement statement = connection.createStatement())
      {
         statement.executeUpdate(sql);
      }
   }
}
