/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/ .
 */
package org.exoplatform.services.jcr.ext.index.persistent.impl;

import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.jcr.RepositoryService;
import org.exoplatform.services.jcr.config.QueryHandlerEntry;
import org.exoplatform.services.jcr.config.RepositoryServiceConfiguration;
import org.exoplatform.services.jcr.core.ManageableRepository;
import org.exoplatform.services.jcr.core.WorkspaceContainerFacade;
import org.exoplatform.services.jcr.ext.BaseStandaloneTest;
import org.exoplatform.services.jcr.ext.index.persistent.JCRIndexingOperationType;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingQueueDAO;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;
import org.exoplatform.services.jcr.impl.core.query.QueryHandler;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;

/**
 * Each node reads the operations of the indexing queue that it did not apply
 * after an id up to which it applied every operation. That id moves on the
 * evidence of the database only, once the operations below it can no longer
 * appear, and is forgotten when the node's marks are removed.
 */
public class JCRIndexingServiceAppliedUpToTest extends BaseStandaloneTest {

  private static final String     THIS_NODE         = "ClusterNodeName";

  private static final String     OTHER_NODE        = "other";

  private static final String     REPOSITORY        = "repo";

  private static final String     WORKSPACE         = "repo_ws";

  // A workspace of no repository: its operations cannot be applied
  private static final String     UNKNOWN_WORKSPACE = "nowhere";

  private static final long       MARGIN            =
                                         TimeUnit.MILLISECONDS.toNanos(JCRIndexingServiceImpl.IN_FLIGHT_OPERATION_MARGIN);

  private JCRIndexingQueueDAOImpl indexingQueueDAO;

  private EntityManagerService    entityManagerService;

  // The real DAO, whose calls the tests count and interrupt
  private JCRIndexingQueueDAO     dao;

  private JCRIndexingServiceImpl  service;

  // The node's monotonic time, which overflows within the tests
  private long                    now;

  private File                    markerFile;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    indexingQueueDAO = ExoContainerContext.getService(JCRIndexingQueueDAOImpl.class);
    entityManagerService = ExoContainerContext.getService(EntityManagerService.class);
    RequestLifeCycle.begin(entityManagerService);
    indexingQueueDAO.deleteAll();
    dao = mock(JCRIndexingQueueDAO.class, delegatesTo(indexingQueueDAO));
    now = Long.MAX_VALUE - TimeUnit.MINUTES.toNanos(5);
    service = new JCRIndexingServiceImpl(null, entityManagerService, repositoryService(), dao, params()) {
      @Override
      long nanoTime() {
        return now;
      }
    };
    markerFile = Files.createTempFile("queueLastOperationID", null).toFile();
    // An unreadable marker: the index gives back every operation of its workspace
    Files.writeString(markerFile.toPath(), "not a marker", StandardCharsets.UTF_8);
  }

  @Override
  protected void tearDown() throws Exception {
    Files.deleteIfExists(markerFile.toPath());
    // The next classes read the same queue: an operation of an unknown workspace would stop them
    indexingQueueDAO.deleteAll();
    RequestLifeCycle.end();
    super.tearDown();
  }

  public void testTheReadBoundMovesOnceTheMarginHasPassedAndNotBefore() throws Exception {
    JCRIndexQueueEntity operation = operation(WORKSPACE);
    pass();
    assertTrue(isApplied(operation.getId()));
    assertEquals(0, service.appliedUpTo());

    now += MARGIN - 1;
    pass();
    assertEquals(0, service.appliedUpTo());

    now += 1;
    pass();
    assertEquals(operation.getId(), service.appliedUpTo());
    // The next read starts after it
    verify(dao, atLeastOnce()).findAllOperationNotExecutedByClusterNode(0, 100, THIS_NODE, operation.getId());
  }

  public void testAnOperationWithALowerIdCommittedWithinTheMarginIsApplied() throws Exception {
    // Its id is taken, its transaction is not committed yet
    JCRIndexQueueEntity late = operation(WORKSPACE);
    long lateId = late.getId();
    JCRIndexQueueEntity following = operation(WORKSPACE);
    indexingQueueDAO.delete(late);
    pass();
    assertTrue(isApplied(following.getId()));

    now += MARGIN / 2;
    pass();
    insert(lateId, WORKSPACE);
    now += TimeUnit.MINUTES.toNanos(1);
    pass();

    assertTrue(isApplied(lateId));
  }

  public void testAnOperationThisNodeCannotApplyKeepsBeingReadAndHoldsTheBound() throws Exception {
    operation(WORKSPACE, THIS_NODE);
    JCRIndexQueueEntity stuck = operation(UNKNOWN_WORKSPACE);
    operation(WORKSPACE, THIS_NODE);
    assertPassFails();

    for (int i = 0; i < 3; i++) {
      now += MARGIN;
      // It is read again: applying it fails again
      assertPassFails();
      assertEquals(stuck.getId() - 1, service.appliedUpTo());
    }
  }

  public void testTheOperationsGivenBackByACopiedIndexAreReadAgain() throws Exception {
    JCRIndexQueueEntity operation = operationAppliedUpToTheBound();

    service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);

    assertEquals(0, service.appliedUpTo());
    assertFalse(isApplied(operation.getId()));
    pass();
    assertTrue(isApplied(operation.getId()));
  }

  public void testTheReadsStartFromTheFirstOperationWhileTheMarksAreRemoved() throws Exception {
    operationAppliedUpToTheBound();
    AtomicLong duringTheRemoval = new AtomicLong(-1);
    doAnswer(invocation -> {
      duringTheRemoval.set(service.appliedUpTo());
      // A pass that runs beside the removal, before it takes the marks
      now += MARGIN;
      service.moveAppliedUpTo();
      assertEquals(0, service.appliedUpTo());
      return indexingQueueDAO.findOperationsOfWorkspaceExecutedByClusterNode(invocation.getArgument(0),
                                                                             invocation.getArgument(1),
                                                                             invocation.getArgument(2));
    }).when(dao).findOperationsOfWorkspaceExecutedByClusterNode(anyString(), anyString(), anyInt());

    service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);

    assertEquals(0, duringTheRemoval.get());
    // What the pass computed while the removal ran is forgotten with it
    assertEquals(0, service.appliedUpTo());
  }

  public void testTheBoundIsForgottenWhenTheRemovalFails() throws Exception {
    JCRIndexQueueEntity operation = operationAppliedUpToTheBound();
    doAnswer(invocation -> {
      throw new IllegalStateException("database down");
    }).when(dao).findOperationsOfWorkspaceExecutedByClusterNode(anyString(), anyString(), anyInt());

    try {
      service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);
      fail();
    } catch (IllegalStateException e) {
      assertEquals("database down", e.getMessage());
    }

    assertEquals(0, service.appliedUpTo());
    // The bound moves again once the removal is over
    now += MARGIN;
    pass();
    assertEquals(operation.getId(), service.appliedUpTo());
  }

  public void testAValueReadAcrossARemovalIsDropped() throws Exception {
    JCRIndexQueueEntity operation = operation(WORKSPACE, THIS_NODE);
    pass();
    now += MARGIN;
    AtomicBoolean removed = new AtomicBoolean();
    doAnswer(invocation -> {
      Long lowest = indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(invocation.getArgument(0),
                                                                                   invocation.getArgument(1));
      // The removal runs between the read and its use
      if (removed.compareAndSet(false, true)) {
        service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);
      }
      return lowest;
    }).when(dao).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());

    service.moveAppliedUpTo();

    assertTrue(removed.get());
    assertEquals(0, service.appliedUpTo());
    pass();
    assertTrue(isApplied(operation.getId()));
  }

  public void testTheMarkerIdIsReadFromTheStartWhenARemovalOverlapsIt() throws Exception {
    JCRIndexQueueEntity first = operation(WORKSPACE, THIS_NODE);
    JCRIndexQueueEntity second = operation(WORKSPACE, THIS_NODE);
    pass();
    now += MARGIN;
    pass();
    assertEquals(second.getId(), service.appliedUpTo());
    service.updateLastNewOperationId(second.getId());
    AtomicBoolean removed = new AtomicBoolean();
    doAnswer(invocation -> {
      Long lowest = indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(invocation.getArgument(0),
                                                                                   invocation.getArgument(1));
      if (removed.compareAndSet(false, true)) {
        service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);
      }
      return lowest;
    }).when(dao).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());

    Long markerId = service.appliedOperationIdBound();

    assertEquals(Long.valueOf(first.getId() - 1), markerId);
  }

  public void testTheMarkerIdIsTheSameAsWithAReadOfTheWholeQueue() throws Exception {
    operation(WORKSPACE, THIS_NODE);
    JCRIndexQueueEntity notApplied = operation(UNKNOWN_WORKSPACE);
    JCRIndexQueueEntity last = operation(WORKSPACE, THIS_NODE);
    assertPassFails();
    now += MARGIN;
    assertPassFails();
    assertEquals(notApplied.getId() - 1, service.appliedUpTo());
    service.updateLastNewOperationId(last.getId());

    Long markerId = service.appliedOperationIdBound();

    assertEquals(Long.valueOf(indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(THIS_NODE, 0) - 1), markerId);
    verify(dao, atLeastOnce()).findLowestOperationIdNotExecutedByClusterNode(THIS_NODE, notApplied.getId() - 1);
  }

  public void testTheFirstMoveSettlesTheOperationsQueuedMoreThanADayBefore() throws Exception {
    JCRIndexQueueEntity queuedTwoDaysAgo = operation(WORKSPACE, daysAgo(2), THIS_NODE);
    operation(WORKSPACE, THIS_NODE);

    pass();

    assertEquals(queuedTwoDaysAgo.getId(), service.appliedUpTo());
    pass();
    pass();
    // Read by the first move only, then once a day
    verify(dao, times(1)).findGreatestIdQueuedBefore(any(Calendar.class));
    now += TimeUnit.DAYS.toNanos(1);
    pass();
    verify(dao, times(2)).findGreatestIdQueuedBefore(any(Calendar.class));
  }

  public void testAnOldOperationThisNodeDidNotApplyStaysAboveTheBoundOfTheFirstMove() throws Exception {
    JCRIndexQueueEntity notApplied = operation(WORKSPACE, daysAgo(3));
    operation(WORKSPACE, daysAgo(2), THIS_NODE);

    pass();

    assertEquals(notApplied.getId() - 1, service.appliedUpTo());
    assertTrue(isApplied(notApplied.getId()));
  }

  public void testTheGreatestIdIsReadAtMostOnceAMinute() throws Exception {
    pass();
    now += TimeUnit.SECONDS.toNanos(30);
    pass();
    now += TimeUnit.SECONDS.toNanos(30) - 1;
    pass();
    verify(dao, times(1)).findGreatestId();

    now += 1;
    pass();
    verify(dao, times(2)).findGreatestId();
  }

  public void testAnOperationCommittedLaterThanTheMarginIsAppliedAfterTheDailyRead() throws Exception {
    JCRIndexQueueEntity late = operation(WORKSPACE);
    long lateId = late.getId();
    JCRIndexQueueEntity following = operation(WORKSPACE);
    indexingQueueDAO.delete(late);
    pass();
    now += MARGIN;
    pass();
    assertEquals(following.getId(), service.appliedUpTo());
    insert(lateId, WORKSPACE);

    now += TimeUnit.DAYS.toNanos(1) - MARGIN - 1;
    pass();
    assertFalse(isApplied(lateId));

    now += 1;
    service.moveAppliedUpTo();
    // The value found replaces the present one, though it is lower
    assertEquals(lateId - 1, service.appliedUpTo());
    pass();
    assertTrue(isApplied(lateId));
  }

  public void testAfterARemovalOfMarksTheNextMoveReadsTheDateAgain() throws Exception {
    JCRIndexQueueEntity operation = operation(WORKSPACE, daysAgo(2), THIS_NODE);
    pass();
    pass();
    assertEquals(operation.getId(), service.appliedUpTo());
    verify(dao, times(1)).findGreatestIdQueuedBefore(any(Calendar.class));

    service.takeTheMarksOfTheIndex(WORKSPACE, markerFile);
    pass();

    verify(dao, times(2)).findGreatestIdQueuedBefore(any(Calendar.class));
    assertEquals(operation.getId() - 1, service.appliedUpTo());
    assertTrue(isApplied(operation.getId()));
  }

  public void testAGreatestIdIsTimedOnceItIsRead() throws Exception {
    JCRIndexQueueEntity operation = operation(WORKSPACE, THIS_NODE);
    AtomicBoolean slow = new AtomicBoolean(true);
    doAnswer(invocation -> {
      Long greatestId = indexingQueueDAO.findGreatestId();
      // The clock moves while the first read runs
      if (slow.getAndSet(false)) {
        now += TimeUnit.MINUTES.toNanos(5);
      }
      return greatestId;
    }).when(dao).findGreatestId();
    service.moveAppliedUpTo();

    now += MARGIN - 1;
    service.moveAppliedUpTo();
    assertEquals(0, service.appliedUpTo());

    now += 1;
    service.moveAppliedUpTo();
    assertEquals(operation.getId(), service.appliedUpTo());
  }

  public void testTheMonotonicTimeIsTheOneOfTheJvm() throws Exception {
    JCRIndexingServiceImpl realTime = new JCRIndexingServiceImpl(null,
                                                                 entityManagerService,
                                                                 repositoryService(),
                                                                 dao,
                                                                 params());

    long before = System.nanoTime();
    long time = realTime.nanoTime();
    long after = System.nanoTime();

    assertTrue(time - before >= 0);
    assertTrue(after - time >= 0);
  }

  public void testASaveMovesNothingAndAsksForNoEvidence() throws Exception {
    service.init(mock(QueryHandler.class), mock(QueryHandlerEntry.class));
    operation(WORKSPACE, daysAgo(2), THIS_NODE);
    JCRIndexQueueEntity operation = operation(WORKSPACE);

    // As the filter calls it at a save
    service.processIndexingQueue();

    assertTrue(isApplied(operation.getId()));
    assertEquals(0, service.appliedUpTo());
    verify(dao, never()).findGreatestId();
    verify(dao, never()).findGreatestIdQueuedBefore(any(Calendar.class));
    verify(dao, never()).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());
  }

  public void testAFailedReadOfTheGreatestIdLeavesTheBoundAndThePass() throws Exception {
    AtomicBoolean down = new AtomicBoolean(true);
    doAnswer(invocation -> {
      failWhile(down);
      return indexingQueueDAO.findGreatestId();
    }).when(dao).findGreatestId();

    assertAFailedMoveLeavesTheBoundAndThePass(down, count -> verify(dao, times(count)).findGreatestId());
  }

  public void testAFailedReadOfTheGreatestIdByDateLeavesTheBoundAndThePass() throws Exception {
    AtomicBoolean down = new AtomicBoolean(true);
    doAnswer(invocation -> {
      failWhile(down);
      return indexingQueueDAO.findGreatestIdQueuedBefore(invocation.getArgument(0));
    }).when(dao).findGreatestIdQueuedBefore(any(Calendar.class));

    assertAFailedMoveLeavesTheBoundAndThePass(down,
                                              count -> verify(dao,
                                                              times(count)).findGreatestIdQueuedBefore(any(Calendar.class)));
  }

  public void testAFailedReadOfTheLowestIdLeavesTheBoundAndThePass() throws Exception {
    AtomicBoolean down = new AtomicBoolean(true);
    doAnswer(invocation -> {
      failWhile(down);
      return indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(invocation.getArgument(0),
                                                                            invocation.getArgument(1));
    }).when(dao).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());

    assertAFailedMoveLeavesTheBoundAndThePass(down,
                                              count -> verify(dao,
                                                              times(count)).findLowestOperationIdNotExecutedByClusterNode(anyString(),
                                                                                                                          anyLong()));
  }

  public void testNoPageIsReadWhenTheServiceStopsDuringTheMove() throws Exception {
    service.init(mock(QueryHandler.class), mock(QueryHandlerEntry.class));
    operation(WORKSPACE);
    doAnswer(invocation -> {
      service.stop();
      return indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(invocation.getArgument(0),
                                                                            invocation.getArgument(1));
    }).when(dao).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());

    service.consumeQueue();

    verify(dao).findLowestOperationIdNotExecutedByClusterNode(anyString(), anyLong());
    verify(dao, never()).findAllOperationNotExecutedByClusterNode(anyInt(), anyInt(), anyString(), anyLong());
  }

  public void testAConsumerRunLeavesNoEntityManagerInItsThread() throws Exception {
    service.init(mock(QueryHandler.class), mock(QueryHandlerEntry.class));
    AtomicBoolean down = new AtomicBoolean();
    doAnswer(invocation -> {
      failWhile(down);
      return indexingQueueDAO.findGreatestId();
    }).when(dao).findGreatestId();
    // As in the consumer's thread, which has no request life cycle open
    RequestLifeCycle.end();
    try {
      assertNull(entityManagerService.getEntityManager());

      service.consumeQueue();
      assertNull(entityManagerService.getEntityManager());

      down.set(true);
      now += TimeUnit.MINUTES.toNanos(1);
      service.consumeQueue();
      verify(dao, times(2)).findGreatestId();
      assertNull(entityManagerService.getEntityManager());
    } finally {
      RequestLifeCycle.begin(entityManagerService);
    }
  }

  /**
   * Runs the consumer's task while one read of the move fails, then once the
   * database answers again
   *
   * @param down whether the read fails
   * @param readTried verifies how many times the failing read was tried
   */
  private void assertAFailedMoveLeavesTheBoundAndThePass(AtomicBoolean down, IntConsumer readTried) throws Exception {
    service.init(mock(QueryHandler.class), mock(QueryHandlerEntry.class));
    JCRIndexQueueEntity queuedTwoDaysAgo = operation(WORKSPACE, daysAgo(2), THIS_NODE);
    JCRIndexQueueEntity notAppliedYet = operation(WORKSPACE);

    service.consumeQueue();

    assertTrue(isApplied(notAppliedYet.getId()));
    assertEquals(0, service.appliedUpTo());
    readTried.accept(1);

    // No new try within the minute, though the database answers again
    down.set(false);
    now += TimeUnit.MINUTES.toNanos(1) - 1;
    service.consumeQueue();
    readTried.accept(1);
    assertEquals(0, service.appliedUpTo());

    now += 1;
    service.consumeQueue();
    readTried.accept(2);
    assertEquals(queuedTwoDaysAgo.getId(), service.appliedUpTo());
  }

  private static void failWhile(AtomicBoolean down) {
    if (down.get()) {
      throw new PersistenceException("database down");
    }
  }

  /**
   * @return an operation this node applied, up to which the bound has moved
   */
  private JCRIndexQueueEntity operationAppliedUpToTheBound() throws Exception {
    JCRIndexQueueEntity operation = operation(WORKSPACE);
    pass();
    now += MARGIN;
    pass();
    assertEquals(operation.getId(), service.appliedUpTo());
    assertTrue(isApplied(operation.getId()));
    return operation;
  }

  // As the consumer's task runs: the move, then the pass
  private void pass() throws Exception {
    service.moveAppliedUpTo();
    service.applyIndexChangesOnJCR();
  }

  private void assertPassFails() {
    try {
      pass();
      fail("The operation that cannot be applied was not read");
    } catch (Exception e) {
      assertTrue(e.getMessage(), e.getMessage().contains(UNKNOWN_WORKSPACE));
    }
  }

  private boolean isApplied(long id) {
    entityManagerService.getEntityManager().clear();
    return indexingQueueDAO.find(id).getNodes().contains(THIS_NODE);
  }

  private JCRIndexQueueEntity operation(String workspace, String... appliedBy) {
    return operation(workspace, Calendar.getInstance(), appliedBy);
  }

  private JCRIndexQueueEntity operation(String workspace, Calendar queuedAt, String... appliedBy) {
    JCRIndexQueueEntity operation = new JCRIndexQueueEntity(UUID.randomUUID().toString(),
                                                            workspace,
                                                            JCRIndexingOperationType.CREATE,
                                                            queuedAt,
                                                            false,
                                                            OTHER_NODE);
    for (String node : appliedBy) {
      operation.addNode(node);
    }
    return indexingQueueDAO.create(operation);
  }

  private void insert(long id, String workspace) {
    EntityManager entityManager = entityManagerService.getEntityManager();
    entityManager.getTransaction().begin();
    entityManager.createNativeQuery("INSERT INTO JCR_INDEXING_QUEUE (INDEXING_QUEUE_ID, JCR_UUID, WORKSPACE, OPERATION_TYPE, "
        + "IS_PARENT_CHANGE, MODIFICATION_DATE) VALUES (:id, :uuid, :workspace, :type, :parent, :date)")
                 .setParameter("id", id)
                 .setParameter("uuid", UUID.randomUUID().toString())
                 .setParameter("workspace", workspace)
                 .setParameter("type", JCRIndexingOperationType.CREATE.ordinal())
                 .setParameter("parent", false)
                 .setParameter("date", new Timestamp(System.currentTimeMillis()))
                 .executeUpdate();
    entityManager.getTransaction().commit();
  }

  private static Calendar daysAgo(int days) {
    Calendar calendar = Calendar.getInstance();
    calendar.add(Calendar.DAY_OF_MONTH, -days);
    return calendar;
  }

  private static RepositoryService repositoryService() throws Exception {
    RepositoryService repositoryService = mock(RepositoryService.class);
    RepositoryServiceConfiguration configuration = mock(RepositoryServiceConfiguration.class);
    when(configuration.getDefaultRepositoryName()).thenReturn(REPOSITORY);
    when(repositoryService.getConfig()).thenReturn(configuration);
    ManageableRepository repository = mock(ManageableRepository.class);
    when(repositoryService.getCurrentRepository()).thenReturn(repository);
    WorkspaceContainerFacade workspaceContainer = mock(WorkspaceContainerFacade.class);
    when(repository.getWorkspaceContainer("ws")).thenReturn(workspaceContainer);
    when(workspaceContainer.getComponent(SearchManager.class)).thenReturn(mock(SearchManager.class));
    return repositoryService;
  }

  private static InitParams params() {
    ValueParam nodeName = new ValueParam();
    nodeName.setName("cluster.node.name");
    nodeName.setValue(THIS_NODE);
    InitParams params = new InitParams();
    params.addParameter(nodeName);
    return params;
  }
}
