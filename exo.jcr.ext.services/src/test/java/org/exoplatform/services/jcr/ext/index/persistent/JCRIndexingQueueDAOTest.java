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
package org.exoplatform.services.jcr.ext.index.persistent;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.hibernate.Session;
import org.hibernate.stat.Statistics;

import org.exoplatform.commons.persistence.impl.EntityManagerService;

import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.services.jcr.ext.BaseStandaloneTest;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingServer;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;
import org.exoplatform.services.jcr.ext.index.persistent.impl.JCRIndexingQueueDAOImpl;

import jakarta.persistence.EntityManager;

/**
 * The indexing queue as the other nodes of a cluster apply it: the removal of a node deletes its pending operations,
 * from a listener no transaction surrounds.
 */
public class JCRIndexingQueueDAOTest extends BaseStandaloneTest
{
   private JCRIndexingQueueDAOImpl indexingQueueDAO;

   @Override
   public void setUp() throws Exception
   {
      super.setUp();
      indexingQueueDAO = ExoContainerContext.getService(JCRIndexingQueueDAOImpl.class);
      RequestLifeCycle.begin(container);
   }

   @Override
   protected void tearDown() throws Exception
   {
      // The next classes read the same queue: an operation of an unknown workspace would stop them
      indexingQueueDAO.deleteAll();
      RequestLifeCycle.end();
      super.tearDown();
   }

   public void testOperationsOfARemovedNodeAreDeletedWithoutATransactionOfTheCaller()
   {
      String jcrUUID = UUID.randomUUID().toString();
      indexingQueueDAO.create(new JCRIndexQueueEntity(jcrUUID,
                                                      "ws",
                                                      JCRIndexingOperationType.CREATE,
                                                      Calendar.getInstance(),
                                                      false,
                                                      "node"));
      long count = indexingQueueDAO.count();

      indexingQueueDAO.deleteOperationsByJCRUUID(jcrUUID);

      assertEquals(count - 1, indexingQueueDAO.count().longValue());
   }

   public void testTheReadsStartAfterTheGivenIdAndKeepTheOrderOfTheDates()
   {
      indexingQueueDAO.deleteAll();
      JCRIndexQueueEntity atTheBound = operation(minutesAgo(3), "other");
      JCRIndexQueueEntity newer = operation(minutesAgo(1), "other");
      JCRIndexQueueEntity older = operation(minutesAgo(2), "other");
      operation(minutesAgo(1), "this-node");

      List<Long> read = ids(indexingQueueDAO.findAllOperationNotExecutedByClusterNode(0, 10, "this-node", atTheBound.getId()));

      // The operation at the bound is not read, the ones above are, oldest date first
      assertEquals(List.of(older.getId(), newer.getId()), read);
      assertEquals(Long.valueOf(newer.getId()),
                   indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode("this-node", atTheBound.getId()));
      assertEquals(Long.valueOf(atTheBound.getId()),
                   indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode("this-node", atTheBound.getId() - 1));
      assertNull(indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode("this-node", older.getId()));
   }

   public void testTheGreatestIdIsReadWhateverTheMarks()
   {
      indexingQueueDAO.deleteAll();
      assertNull(indexingQueueDAO.findGreatestId());

      operation(minutesAgo(2), "other");
      JCRIndexQueueEntity greatest = operation(minutesAgo(3), "this-node");

      assertEquals(Long.valueOf(greatest.getId()), indexingQueueDAO.findGreatestId());
   }

   public void testTheGreatestIdQueuedBeforeATimeIsTheGreatestIdNotTheLatestDate()
   {
      indexingQueueDAO.deleteAll();
      Calendar aDayAgo = minutesAgo(24 * 60);
      assertNull(indexingQueueDAO.findGreatestIdQueuedBefore(aDayAgo));

      operation(minutesAgo(3 * 24 * 60), "other");
      operation(minutesAgo(2 * 24 * 60), "other");
      JCRIndexQueueEntity queuedEarliestWithTheGreatestId = operation(minutesAgo(4 * 24 * 60), "other");
      // Queued since that time, with a greater id
      operation(minutesAgo(1), "other");

      assertEquals(Long.valueOf(queuedEarliestWithTheGreatestId.getId()), indexingQueueDAO.findGreatestIdQueuedBefore(aDayAgo));
   }

   public void testTheMarksOfABatchOfOperationsAreReadByOneStatement()
   {
      indexingQueueDAO.deleteAll();
      for (int i = 0; i < 5; i++)
      {
         operation(minutesAgo(1), "other");
      }
      EntityManager entityManager = ExoContainerContext.getService(EntityManagerService.class).getEntityManager();
      entityManager.clear();
      Statistics statistics = entityManager.unwrap(Session.class).getSessionFactory().getStatistics();
      statistics.setStatisticsEnabled(true);
      statistics.clear();
      try
      {
         List<JCRIndexQueueEntity> operations =
            indexingQueueDAO.findAllOperationNotExecutedByClusterNode(0, 100, "this-node", 0);

         assertEquals(5, operations.size());
         operations.forEach(operation -> assertEquals(1, operation.getNodes().size()));
         // The operations, then their marks
         assertEquals(2, statistics.getPrepareStatementCount());
      }
      finally
      {
         statistics.setStatisticsEnabled(false);
      }
   }

   public void testTheOperationsOfANodeAreFoundByAnIndexOnItsUUID()
   {
      List<String> indexedFirst =
         ExoContainerContext.getService(EntityManagerService.class).getEntityManager().unwrap(Session.class)
                            .doReturningWork(connection -> {
                               List<String> columns = new ArrayList<>();
                               try (ResultSet indexes = connection.getMetaData()
                                                                  .getIndexInfo(null, null, "JCR_INDEXING_QUEUE", false, false))
                               {
                                  while (indexes.next())
                                  {
                                     if (indexes.getShort("ORDINAL_POSITION") == 1)
                                     {
                                        columns.add(indexes.getString("COLUMN_NAME"));
                                     }
                                  }
                               }
                               return columns;
                            });

      assertTrue("The columns an index of the queue starts with: " + indexedFirst, indexedFirst.contains("JCR_UUID"));
   }

   public void testOperationsQueuedBeforeATimeAreReadInIdOrderWithinTheIds()
   {
      indexingQueueDAO.deleteAll();
      JCRIndexQueueEntity first = operation(minutesAgo(10), "node");
      operation(minutesAgo(1), "node");
      JCRIndexQueueEntity second = operation(minutesAgo(12), "node");
      JCRIndexQueueEntity third = operation(minutesAgo(11), "node");
      Calendar before = minutesAgo(5);

      assertEquals(List.of(first.getId(), second.getId()),
                   ids(indexingQueueDAO.findOperationsQueuedBefore(before, 0, third.getId(), 2)));
      assertEquals(List.of(second.getId(), third.getId()),
                   ids(indexingQueueDAO.findOperationsQueuedBefore(before, first.getId(), third.getId(), 10)));
      assertEquals(List.of(second.getId()),
                   ids(indexingQueueDAO.findOperationsQueuedBefore(before, first.getId(), second.getId(), 10)));
   }

   public void testTheOperationsOfTheGivenIdsAreDeletedWithTheirMarksWithoutATransactionOfTheCaller()
   {
      indexingQueueDAO.deleteAll();
      JCRIndexQueueEntity removed = operation(minutesAgo(1), "node");
      JCRIndexQueueEntity kept = operation(minutesAgo(1), "node");

      indexingQueueDAO.deleteOperations(List.of(removed.getId()));

      EntityManager entityManager = ExoContainerContext.getService(EntityManagerService.class).getEntityManager();
      entityManager.clear();
      assertEquals(List.of(kept.getId()), ids(indexingQueueDAO.findAll()));
      Number marks = (Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM JCR_INDEXING_QUEUE_NODES"
         + " WHERE INDEXING_QUEUE_ID = " + removed.getId()).getSingleResult();
      assertEquals(0, marks.intValue());
   }

   public void testThePurgeOnlyMovesForward()
   {
      EntityManager entityManager = ExoContainerContext.getService(EntityManagerService.class).getEntityManager();
      forgetThePurge(entityManager);
      try
      {
         // The lock creates the row when the database has none
         indexingQueueDAO.lockPurge();
         assertEquals(0, indexingQueueDAO.findPurge().getPurgedUpToId());

         Calendar twoDaysAgo = minutesAgo(2 * 24 * 60);
         indexingQueueDAO.raisePurgedUpTo(5, twoDaysAgo);
         indexingQueueDAO.raisePurgedUpTo(3, minutesAgo(3 * 24 * 60));
         entityManager.clear();
         assertEquals(5, indexingQueueDAO.findPurge().getPurgedUpToId());
         assertEquals(twoDaysAgo.getTimeInMillis(), indexingQueueDAO.findPurge().getPurgedUpTo().getTimeInMillis());

         Calendar aDayAgo = minutesAgo(24 * 60);
         indexingQueueDAO.raisePurgedUpTo(7, aDayAgo);
         entityManager.clear();
         assertEquals(7, indexingQueueDAO.findPurge().getPurgedUpToId());
         assertEquals(aDayAgo.getTimeInMillis(), indexingQueueDAO.findPurge().getPurgedUpTo().getTimeInMillis());
      }
      finally
      {
         forgetThePurge(entityManager);
      }
   }

   public void testTheServersAreKeptByName()
   {
      removeTheServers();
      try
      {
         indexingQueueDAO.saveServer("node1", new JCRIndexingServer(null, 10, false, null, null));
         indexingQueueDAO.saveServer("node2", new JCRIndexingServer(5L, 20, true, 6L, 8L));
         indexingQueueDAO.saveServer("node1", new JCRIndexingServer(7L, 30, false, null, null));

         assertEquals(Map.of("node1", new JCRIndexingServer(7L, 30, false, null, null), "node2", new JCRIndexingServer(5L, 20, true, 6L, 8L)),
                      indexingQueueDAO.findServers());

         indexingQueueDAO.removeServer("node1");
         assertEquals(Set.of("node2"), indexingQueueDAO.findServers().keySet());
      }
      finally
      {
         removeTheServers();
      }
   }

   public void testTheNamesThatHaveAMarkAreRead()
   {
      indexingQueueDAO.deleteAll();
      assertEquals(Set.of(), indexingQueueDAO.findNodeNames());

      JCRIndexQueueEntity operation = operation(minutesAgo(1), "node1");
      operation.addNode("node2");
      indexingQueueDAO.update(operation);
      operation(minutesAgo(1), "node1");

      assertEquals(Set.of("node1", "node2"), indexingQueueDAO.findNodeNames());
   }

   private void removeTheServers()
   {
      indexingQueueDAO.findServers().keySet().forEach(indexingQueueDAO::removeServer);
   }

   private static void forgetThePurge(EntityManager entityManager)
   {
      entityManager.getTransaction().begin();
      entityManager.createQuery("DELETE FROM JCRIndexingPurge purge").executeUpdate();
      entityManager.getTransaction().commit();
      entityManager.clear();
   }

   private JCRIndexQueueEntity operation(Calendar queuedAt, String node)
   {
      return indexingQueueDAO.create(new JCRIndexQueueEntity(UUID.randomUUID().toString(),
                                                             "ws",
                                                             JCRIndexingOperationType.CREATE,
                                                             queuedAt,
                                                             false,
                                                             node));
   }

   private static Calendar minutesAgo(int minutes)
   {
      Calendar calendar = Calendar.getInstance();
      calendar.add(Calendar.MINUTE, -minutes);
      return calendar;
   }

   private static List<Long> ids(List<JCRIndexQueueEntity> operations)
   {
      return operations.stream().map(JCRIndexQueueEntity::getId).collect(Collectors.toList());
   }
}
