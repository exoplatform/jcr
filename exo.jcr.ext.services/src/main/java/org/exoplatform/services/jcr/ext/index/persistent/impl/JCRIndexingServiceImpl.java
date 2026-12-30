/* 
 * Copyright (C) 2003-2020 eXo Platform SAS.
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import javax.jcr.RepositoryException;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.picocontainer.Startable;

import org.exoplatform.commons.api.persistence.ExoTransactional;
import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.commons.utils.IOUtil;
import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.PortalContainer;
import org.exoplatform.container.RootContainer;
import org.exoplatform.container.RootContainer.PortalContainerPostInitTask;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.services.jcr.RepositoryService;
import org.exoplatform.services.jcr.config.QueryHandlerEntry;
import org.exoplatform.services.jcr.config.QueryHandlerParams;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.core.ManageableRepository;
import org.exoplatform.services.jcr.core.WorkspaceContainerFacade;
import org.exoplatform.services.jcr.ext.index.persistent.JCRIndexingOperationType;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingQueueDAO;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingServer;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingService;
import org.exoplatform.services.jcr.ext.index.persistent.api.TransientQueueEntrySet;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexPurgeEntity;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;
import org.exoplatform.services.jcr.ext.index.persistent.filter.KeptIndexRecoveryFilter;
import org.exoplatform.services.jcr.ext.index.persistent.model.PurgedBatch;
import org.exoplatform.services.jcr.ext.index.persistent.model.QueueIdSample;
import org.exoplatform.services.jcr.impl.core.query.ChangesFilterListsWrapper;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.QueryHandler;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.ChangesHolder;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;

import jakarta.persistence.EntityManager;
import jakarta.servlet.ServletContext;

/**
 * Its transactional methods keep {@code @ExoTransactional}, deprecated for new
 * code: {@code @ContainerTransactional(atomic = true)} rolls back what a method
 * wrote before it threw, where this one commits it, and opens a request lifecycle
 * around the call
 */
public class JCRIndexingServiceImpl implements JCRIndexingService, Startable {

  public static final String                                  LAST_OPERATION_FILE_NAME              = "lastOperationID";

  /**
   * The time given to an operation being written to the queue to be committed,
   * each in its own short transaction, and to the clock difference between two
   * cluster nodes. For the reads' lower bound: an operation committed more than
   * 10 minutes after its id was given is read within a day, and applied
   * after the operations queued meanwhile
   */
  public static final long                                    IN_FLIGHT_OPERATION_MARGIN            = 10L * 60 * 1000;

  /**
   * How often the greatest id of the queue is read, to find the ids that are
   * settled
   */
  private static final long                                   QUEUE_ID_SAMPLE_PERIOD_NANOS          = TimeUnit.MINUTES.toNanos(1);

  /**
   * The age, by its date, from which an operation's id is settled: far beyond
   * any clock difference between the cluster nodes
   */
  private static final long                                   SETTLED_BY_DATE_AGE_MILLIS            = TimeUnit.DAYS.toMillis(1);

  /**
   * How often the whole queue is read again to move the reads' lower bound
   */
  private static final long                                   WHOLE_READ_PERIOD_NANOS               = TimeUnit.DAYS.toNanos(1);

  /**
   * How long after a failed move of the reads' lower bound the next try waits
   */
  private static final long                                   FAILED_MOVE_RETRY_NANOS               = TimeUnit.MINUTES.toNanos(1);

  /**
   * In each workspace's index directory: an operation id up to which the index
   * holds every queue operation, the cluster node that wrote it and the time it
   * read that id. A copy of the index from another node brings that node's file
   * along.
   */
  public static final String                                  WORKSPACE_LAST_OPERATION_FILE_NAME    = "queueLastOperationID";

  private static final long                                   SERVER_WRITE_PERIOD_MILLIS            = TimeUnit.HOURS.toMillis(1);

  private static final int                                    DEFAULT_RETENTION_DAYS                = 7;

  private static final int                                    DEFAULT_ABSENT_SERVER_DAYS            = 30;

  private static final long                                   PURGE_PERIOD_HOURS                    = 1;

  private static final long                                   PURGE_RUN_NANOS                       = TimeUnit.MINUTES.toNanos(10);

  private static final int                                    PURGE_BATCH_SIZE                      = 500;

  private static final String                                 PENDING_MARKER_PREFIX                 = "marks pending on ";

  private static final Log                                    LOG                                   =
                                                                  ExoLogger.getLogger(JCRIndexingServiceImpl.class);

  private static final long                                   STOP_WAIT_SECONDS                     = 5;

  private static final String                                 CLUSTER_NODE_NAME_PARAMETER           = "cluster.node.name";

  private static final String                                 BATCH_NUMBER_PARAM                    = "batch.number";

  private static final String                                 QUEUE_PROCESSING_PERIOD_SECONDS_PARAM = "queue.periodicity.seconds";

  private static final String                                 RETENTION_DAYS_PARAM                  = "queue.retention.days";

  private static final String                                 PURGE_ENABLED_PARAM                   = "queue.purge.enabled";

  private static final String                                 ABSENT_SERVER_DAYS_PARAM              = "queue.absent.server.days";

  private static final String                                 SERVER_NAME_COMMAND_ID                =
                                                                                     JCRIndexingService.class.getName()
                                                                                         + "-serverName";

  private final JCRIndexingQueueDAO                           indexingQueueDAO;

  private final RepositoryService                             repositoryService;

  private final EntityManagerService                          entityManagerService;

  private String                                              repositoryName;

  private String                                              clusterNodeName;

  private ThreadLocal<Boolean>                                isIndexingLocally                     = new ThreadLocal<>();

  private int                                                 queueProcessingPeriod                 = 5;

  private final ConcurrentLinkedQueue<TransientQueueEntrySet> transientQueueToPersist               =
                                                                                      new ConcurrentLinkedQueue<>();

  private ScheduledExecutorService                            filePersisterThread                   =
                                                                                  Executors.newSingleThreadScheduledExecutor();

  private ScheduledExecutorService                            queueProducingJobService              =
                                                                                       Executors.newSingleThreadScheduledExecutor();

  private ScheduledExecutorService                            queueConsumingJobService              =
                                                                                       Executors.newSingleThreadScheduledExecutor();

  private AtomicBoolean                                       indexingOperationIsRunning            = new AtomicBoolean();

  private AtomicLong                                          storedLastOperationId                 = new AtomicLong(0);

  private AtomicLong                                          localLastOperationId                  = null;

  private File                                                localLastOperationFile                = null;

  private final Map<String, WorkspaceIndex>                   workspaceIndexes                      = new ConcurrentHashMap<>();

  private final Object                                        appliedUpToLock                       = new Object();

  // An operation id up to which this node applied every operation of the queue,
  // see appliedUpTo(). Guarded by appliedUpToLock, as the next two fields
  private long                                                appliedUpTo;

  // The removals of this node's marks in progress
  private int                                                 markRemovals;

  // Counts the starts and the ends of the removals of this node's marks
  private long                                                markRemovalSteps;

  // The queue consumer's task alone moves appliedUpTo: its thread alone reads
  // and writes the next six fields
  private final Deque<QueueIdSample>                          queueIdSamples                        = new ArrayDeque<>();

  // The greatest id of the samples older than the margin
  private long                                                settledSampleId;

  // A sample matured and no move has used it yet
  private boolean                                             sampleMatured;

  // markRemovalSteps at the last read of the whole queue, -1 before the first
  private long                                                wholeReadRemovalSteps                 = -1;

  private long                                                wholeReadNanoTime;

  // The time of the last move, when it failed
  private Long                                                failedMoveNanoTime;

  private int                                                 batchNumber                           = 100;

  private ExoContainer                                        container;

  private boolean                                             initialized;

  private ScheduledExecutorService                            queuePurgingJobService                =
                                                                                     Executors.newSingleThreadScheduledExecutor();

  private int                                                 retentionDays                         = DEFAULT_RETENTION_DAYS;

  private boolean                                             purgeEnabled                          = true;

  private RPCService                                          clusterRpcService;

  private int                                                 absentServerDays                      = DEFAULT_ABSENT_SERVER_DAYS;

  // Set at start when this node's index lacks operations purged from the queue:
  // the date of the last one, and the start of its last complete pass before
  private Long                                                missingUpTo;

  private Long                                                lastPassBeforeMissing;

  // The date of the last operation purged at start, null when none was
  private Long                                                purgedUpTo;

  // True once this start read what the queue knows of this node
  private boolean                                             registered;

  // An index of this node lacks purged operations: it was kept, or copied from a
  // node whose index lacks them
  private boolean                                             indexLacksOperations;

  // Waiting for a complete pass which starts after they are added
  private final Queue<Runnable>                               afterThePass                          = new ConcurrentLinkedQueue<>();

  // Their pass is done: the queue consumer's task runs them
  private final Queue<Runnable>                               dueTasks                              = new ConcurrentLinkedQueue<>();

  // Answers this node's name, for another node to read its entry
  private RemoteCommand                                       serverNameCommand;

  // Set by the periodic write, which starts once every index is open
  private boolean                                             indexesOpened;

  // The start of this node's last complete pass over the queue, 0 before the
  // first
  private volatile long                                       lastCompletePass;

  private long                                                lastServerWrite;

  // The last warning of a write of this node's entry that failed
  private Long                                                writeWarningTime;

  public JCRIndexingServiceImpl(ExoContainerContext containerContext,
                                EntityManagerService entityManagerService,
                                RepositoryService repositoryService,
                                JCRIndexingQueueDAO indexingQueueDAO,
                                InitParams params) {
    // The container that owns this service, known from the start: the indexing
    // tasks are scheduled whatever ran before the start
    this.container = containerContext == null ? null : containerContext.getContainer();
    this.indexingQueueDAO = indexingQueueDAO;
    this.repositoryService = repositoryService;
    this.entityManagerService = entityManagerService;

    if (params.containsKey(BATCH_NUMBER_PARAM)) {
      String batchNumberValue = params.getValueParam(BATCH_NUMBER_PARAM).getValue();
      try {
        batchNumber = Integer.parseInt(batchNumberValue);
      } catch (NumberFormatException e) {
        LOG.warn("Invalid parameter {} with value {}. default value will be used",
                 BATCH_NUMBER_PARAM,
                 batchNumberValue,
                 batchNumber);
      }
    }

    if (params.containsKey(QUEUE_PROCESSING_PERIOD_SECONDS_PARAM)) {
      String value = params.getValueParam(QUEUE_PROCESSING_PERIOD_SECONDS_PARAM).getValue();
      try {
        queueProcessingPeriod = Integer.parseInt(value);
      } catch (NumberFormatException e) {
        LOG.warn("Invalid parameter {} with value {}. default value will be used",
                 QUEUE_PROCESSING_PERIOD_SECONDS_PARAM,
                 value,
                 queueProcessingPeriod);
      }
    }
    if (params.containsKey(RETENTION_DAYS_PARAM)) {
      String value = params.getValueParam(RETENTION_DAYS_PARAM).getValue();
      int days = NumberUtils.toInt(value, 0);
      if (days > 0) {
        retentionDays = days;
      } else {
        LOG.warn("Invalid parameter {} with value {}, {} days are used", RETENTION_DAYS_PARAM, value, retentionDays);
      }
    }
    if (params.containsKey(ABSENT_SERVER_DAYS_PARAM)) {
      String value = params.getValueParam(ABSENT_SERVER_DAYS_PARAM).getValue();
      int days = NumberUtils.toInt(value, 0);
      if (days > 0) {
        absentServerDays = days;
      } else {
        LOG.warn("Invalid parameter {} with value {}, {} days are used", ABSENT_SERVER_DAYS_PARAM, value, absentServerDays);
      }
    }
    if (absentServerDays < retentionDays) {
      LOG.warn("Parameter {} is below {}: the purge waits {} days for an absent server",
               ABSENT_SERVER_DAYS_PARAM,
               RETENTION_DAYS_PARAM,
               retentionDays);
      absentServerDays = retentionDays;
    }
    if (params.containsKey(PURGE_ENABLED_PARAM)) {
      purgeEnabled = !"false".equalsIgnoreCase(StringUtils.trim(params.getValueParam(PURGE_ENABLED_PARAM).getValue()));
    }
    clusterNodeName =
                    params.containsKey(CLUSTER_NODE_NAME_PARAMETER) ? params.getValueParam(CLUSTER_NODE_NAME_PARAMETER).getValue()
                                                                    : null;
    if (StringUtils.isBlank(clusterNodeName)) {
      throw new IllegalStateException(CLUSTER_NODE_NAME_PARAMETER + " parameter is empty");
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public synchronized void processIndexingQueue() throws Exception {
    if (!initialized || isIndexingInCurrentThread()) {
      return;
    }
    isIndexingLocally.set(true);
    computeCurrentContainer();
    RequestLifeCycle.begin(entityManagerService);
    try {
      applyIndexChangesOnJCR();
    } finally {
      isIndexingLocally.remove();
      RequestLifeCycle.end();
    }
  }

  @Override
  public void start() {
    if (container instanceof PortalContainer) {
      addInitTask((PortalContainer) container, new PortalContainerPostInitTask() {
        @Override
        public void execute(ServletContext context, PortalContainer portalContainer) {
          scheduleIndexTasks();
        }
      });
    } else {
      LOG.info("JCR indexing queue tasks not scheduled: the service runs outside a portal container");
    }
  }

  void addInitTask(PortalContainer portalContainer, PortalContainerPostInitTask task) {
    PortalContainer.addInitTask(portalContainer.getPortalContext(), task);
  }

  /**
   * Wraps a task scheduled at a fixed rate so that it keeps its schedule: a
   * throwable that leaves the task cancels all its later runs, silently.
   *
   * @param name the task's name, for the log
   * @param task the task
   * @return a task that logs any throwable and returns
   */
  static Runnable keepingItsSchedule(String name, Runnable task) {
    return () -> {
      try {
        task.run();
      } catch (Throwable e) { // NOSONAR a throwable leaving a scheduled task would cancel its later runs
        LOG.error("Error while running the JCR indexing task '{}'", name, e);
      }
    };
  }

  @Override
  public void stop() {
    // The producer and the persister end without an interrupt, which could cut
    // a write short: no run of theirs starts once they are shut down
    if (!queueProducingJobService.isShutdown()) {
      queueProducingJobService.shutdown();
    }
    // A purge ends after its current batch
    if (!queuePurgingJobService.isShutdown()) {
      queuePurgingJobService.shutdown();
    }
    if (!queueConsumingJobService.isShutdown() && !queueConsumingJobService.isTerminated()) {
      queueConsumingJobService.shutdownNow();
    }
    if (!filePersisterThread.isShutdown()) {
      filePersisterThread.shutdown();
    }
    // The index changes of the last period are still in memory: written to the
    // queue now, the other nodes apply them. This run waits on the service's
    // monitor for a run of the producer, or of the consumer, that started before
    // the shutdown: the consumer's run ends after its current batch, and one
    // still moving the reads' lower bound, outside that monitor, starts no pass
    keepingItsSchedule("queue producer at stop", this::persistQueueOperations).run();
    // After the queue, so that the stored id includes the operations just added,
    // and after a run of the persister that started before the shutdown
    awaitTermination(filePersisterThread, "last operation id persister");
    if (localLastOperationId != null) {
      // Otherwise this node neither queued nor applied an operation since its start
      keepingItsSchedule("last operation id persister at stop", this::persistLastOperationId).run();
    }
    writeThisServer(true);
    awaitTermination(queuePurgingJobService, "queue purge");
    if (serverNameCommand != null) {
      clusterRpcService.unregisterCommand(serverNameCommand);
    }
  }

  /**
   * The id after which the operations this node did not apply are read. It is
   * only a lower bound of the reads, kept in memory and never written: every
   * operation up to it was applied by this node. {@link #moveAppliedUpTo()}
   * moves it, on the evidence of the database only. The removal of this node's
   * marks runs beside it: the id reads 0 while a removal runs and is 0 when it
   * ends, and a value that a move or the marker writer computed across the start
   * or the end of a removal is dropped. A removal that starts after a read of
   * the id can hide, from that one read, operations it gives back: the next
   * pass, which starts from 0, reads them.
   *
   * @return the id, 0 while this node's marks are being removed
   */
  long appliedUpTo() {
    synchronized (appliedUpToLock) {
      return markRemovals > 0 ? 0 : appliedUpTo;
    }
  }

  /**
   * @return the node's monotonic time, in nanoseconds, which neither the rows'
   *         dates nor a change of the clock move
   */
  long nanoTime() {
    return System.nanoTime();
  }

  /**
   * @return the node's clock, in milliseconds, which the operations' dates come
   *         from
   */
  long currentTimeMillis() {
    return System.currentTimeMillis();
  }

  /**
   * Moves {@link #appliedUpTo()}. The queue consumer's task alone calls it,
   * before its pass and outside the lock of {@link #processIndexingQueue()}, so
   * that a save never waits for these reads. It has its own request life cycle,
   * and each read its own transaction.
   * <p>
   * The greatest id of the queue, read at most once a minute, is settled
   * {@link #IN_FLIGHT_OPERATION_MARGIN} later. When such a sample matures, the
   * operations this node did not mark are read from the present value, which
   * becomes the settled id, or the id before the lowest of them when that one is
   * lower: an operation that this node cannot apply keeps being read. At the
   * first move, after a removal of this node's marks and once a day, they are
   * read from the first operation, the greatest id queued more than one day
   * before is settled too, and the value found replaces the present one even
   * when lower: an operation committed more than 10 minutes after its id was
   * given is read within a day, and applied after the operations queued
   * meanwhile.
   * <p>
   * A failure is logged and leaves the value as it is; the next try comes a
   * minute later at the earliest.
   */
  void moveAppliedUpTo() {
    if (failedMoveNanoTime != null && nanoTime() - failedMoveNanoTime < FAILED_MOVE_RETRY_NANOS) {
      return;
    }
    try {
      RequestLifeCycle.begin(entityManagerService);
      try {
        readAppliedUpTo();
      } finally {
        RequestLifeCycle.end();
      }
      failedMoveNanoTime = null;
    } catch (RuntimeException e) {
      failedMoveNanoTime = nanoTime();
      LOG.warn("Could not move the id after which the queue operations are read: it stays, next try in a minute", e);
    }
  }

  private void readAppliedUpTo() {
    long removalSteps;
    long from;
    synchronized (appliedUpToLock) {
      removalSteps = markRemovalSteps;
      from = appliedUpTo();
    }
    long now = nanoTime();
    while (!queueIdSamples.isEmpty()
        && now - queueIdSamples.peekFirst().nanoTime() >= TimeUnit.MILLISECONDS.toNanos(IN_FLIGHT_OPERATION_MARGIN)) {
      settledSampleId = Math.max(settledSampleId, queueIdSamples.pollFirst().queueId());
      sampleMatured = true;
    }
    QueueIdSample newest = queueIdSamples.peekLast();
    if (newest == null || now - newest.nanoTime() >= QUEUE_ID_SAMPLE_PERIOD_NANOS) {
      Long greatestId = indexingQueueDAO.findGreatestId();
      // Timed after the read, so that the id is never settled early
      queueIdSamples.addLast(new QueueIdSample(nanoTime(), greatestId == null ? 0 : greatestId));
    }
    boolean wholeQueue = removalSteps != wholeReadRemovalSteps || now - wholeReadNanoTime >= WHOLE_READ_PERIOD_NANOS;
    long settledId = settledSampleId;
    if (wholeQueue) {
      Calendar before = Calendar.getInstance();
      before.setTimeInMillis(before.getTimeInMillis() - SETTLED_BY_DATE_AGE_MILLIS);
      Long greatestIdByDate = indexingQueueDAO.findGreatestIdQueuedBefore(before);
      if (greatestIdByDate != null) {
        settledId = Math.max(settledId, greatestIdByDate);
      }
      from = 0;
    }
    if (wholeQueue || (sampleMatured && settledId > from)) {
      Long lowestNotApplied = indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(clusterNodeName, from);
      synchronized (appliedUpToLock) {
        if (removalSteps != markRemovalSteps) {
          return;
        }
        appliedUpTo = lowestNotApplied == null ? settledId : Math.min(settledId, lowestNotApplied - 1);
      }
      if (wholeQueue) {
        wholeReadRemovalSteps = removalSteps;
        wholeReadNanoTime = now;
      }
    }
    sampleMatured = false;
  }

  private void startMarkRemoval() {
    synchronized (appliedUpToLock) {
      markRemovals++;
      markRemovalSteps++;
    }
  }

  private void endMarkRemoval() {
    synchronized (appliedUpToLock) {
      markRemovals--;
      markRemovalSteps++;
      appliedUpTo = 0;
    }
  }

  /**
   * @return the lowest id of the operations this node did not apply, or null
   *         when it applied them all
   */
  private Long findLowestOperationIdNotApplied() {
    long removalSteps;
    long from;
    synchronized (appliedUpToLock) {
      removalSteps = markRemovalSteps;
      from = appliedUpTo();
    }
    Long lowestNotApplied = indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(clusterNodeName, from);
    synchronized (appliedUpToLock) {
      if (removalSteps == markRemovalSteps) {
        return lowestNotApplied;
      }
    }
    // Marks were removed below the id the read started from: read them all
    return indexingQueueDAO.findLowestOperationIdNotExecutedByClusterNode(clusterNodeName, 0);
  }

  private static void awaitTermination(ScheduledExecutorService executor, String name) {
    try {
      if (!executor.awaitTermination(STOP_WAIT_SECONDS, TimeUnit.SECONDS)) {
        LOG.warn("The JCR indexing task '{}' did not end within {} seconds of the stop", name, STOP_WAIT_SECONDS);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void applyIndexChangesOnQueue(ChangesFilterListsWrapper changes, String workspaceId) {
    applyIndexChangesOnQueue(changes.getRemovedNodes(),
                             changes.getAddedNodes(),
                             changes.getParentRemovedNodes(),
                             changes.getParentAddedNodes(),
                             workspaceId);
  }

  @Override
  public void applyIndexChangesOnQueue(final Set<String> removedNodes,
                                       final Set<String> addedNodes,
                                       final Set<String> parentRemovedNodes,
                                       final Set<String> parentAddedNodes,
                                       String workspaceId) {
    transientQueueToPersist.offer(new TransientQueueEntrySet(workspaceId,
                                                             removedNodes,
                                                             addedNodes,
                                                             parentRemovedNodes,
                                                             parentAddedNodes));
  }

  /**
   * Update Queue, JCR indexes and status file. {@inheritDoc}
   */
  @Override
  public synchronized void init(QueryHandler handler, QueryHandlerEntry config) {
    if (initialized) {
      return;
    }

    LOG.debug("Initialize JCR QUEUE Indexing Service");

    QueryHandlerContext context = handler == null ? null : handler.getContext();
    clusterRpcService = context == null ? null : context.getRPCService();
    if (clusterRpcService == null) {
      LOG.warn("No RPC service: the indexing queue is not purged");
    } else {
      serverNameCommand = clusterRpcService.registerCommand(serverNameCommand());
    }
    retrieveLocalLastOperationFile();
    // Before this node reads or marks the queue: from here on a purge waits for it
    registerThisServer();
    if (this.localLastOperationFile == null || !this.localLastOperationFile.exists()) {
      try {
        // Retrieve file from coordinator if it doesn't exist locally and this
        // server holds no index: its indexes are then copied from the
        // coordinator, and the Queue status has to be updated
        String indexDirPath = config.getParameter(QueryHandlerParams.PARAM_INDEX_DIR).getValue();
        retrieveLastOperationIDFromCoordinator(handler, indexDirPath);
      } catch (Exception e) {
        LOG.warn("Unable to retrieve lastOperation file from coordinator", e);
      }
    }

    // After retrieving index from coordinator, or just starting up, force
    // update index status of indexes synchronously
    if (this.localLastOperationFile != null && this.localLastOperationFile.exists()) {
      // Update Queue with last status if the indexes was manually copied from
      // coordinator
      updateQueueSwitchStatusInFile();
    }
    initialized = true;
  }

  private RemoteCommand serverNameCommand() {
    return new RemoteCommand() {
      @Override
      public String getId() {
        return SERVER_NAME_COMMAND_ID;
      }

      @Override
      public Serializable execute(Serializable[] args) {
        return clusterNodeName;
      }
    };
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void replaceIndexBehindThePurge(QueryHandler handler) {
    QueryHandlerContext context = handler.getContext();
    String indexDirectory = context.getIndexDirectory();
    if (StringUtils.isBlank(indexDirectory)) {
      return;
    }
    if (handler instanceof SearchIndex searchIndex && !namesItsRecoveryFilters(context)) {
      // In place of the engine's default filter, which replaces an index whose
      // document count differs from the coordinator's
      searchIndex.addRecoveryFilterClass(KeptIndexRecoveryFilter.class.getName());
    }
    File directory = new File(indexDirectory);
    IndexReplacement.endAnInterruptedReplacement(directory);
    boolean copies = copiesTheIndexOfAnotherServer(handler);
    if (!IndexReplacement.holdsAnIndex(directory)) {
      // An empty index is copied or built at its opening
      if (copies) {
        takeWhatTheCoordinatorsCopyLacks(directory);
      }
      return;
    }
    if (missingUpTo == null) {
      return;
    }
    Exception failure = null;
    if (copies) {
      JCRIndexingServer coordinator = coordinatorEntry();
      if (coordinator != null && !lacksOperations(coordinator)) {
        try {
          IndexReplacement.replaceByTheCoordinatorsIndex(context, directory);
          LOG.warn("The index {} lacked operations purged from the indexing queue: it was replaced by a copy of the coordinator's",
                   directory.getAbsolutePath());
          return;
        } catch (Exception e) {
          failure = e;
        }
      }
    }
    if (!IndexReplacement.holdsAnIndex(directory)) {
      LOG.error("Neither the copy nor the former index could take the place of the index {}: both are beside it, and its empty"
          + " place is filled at its opening",
                directory.getAbsolutePath(),
                failure);
      return;
    }
    indexLacksOperations = true;
    Instant upTo = Instant.ofEpochMilli(missingUpTo);
    // A later last pass than the purged date says nothing of this index
    Object from = lastPassBeforeMissing != null && lastPassBeforeMissing < missingUpTo ?
                                                                                       Instant.ofEpochMilli(lastPassBeforeMissing) :
                                                                                       "an unknown time";
    String advice = isCopiedFromTheCoordinator(handler) ?
        "Restart the server while the cluster's coordinator is a server whose index lacks none, to copy that index. When no"
            + " server's index is complete, only an administrator's rebuild of an index from the repository restores them" :
        "Its configuration copies no other server's index: only an administrator's rebuild of its index from the repository"
            + " restores them";
    String message = "The index {} lacks indexing operations queued from {} to {}, which were purged from the queue. " + advice;
    if (failure == null) {
      LOG.error(message, directory.getAbsolutePath(), from, upTo);
    } else {
      LOG.error(message, directory.getAbsolutePath(), from, upTo, failure);
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void runAfterTheNextCompletePass(Runnable task) {
    afterThePass.add(task);
  }

  /**
   * @return true when the index's configuration names its recovery filters,
   *         which are then left as they are; false when it cannot be read, so
   *         that the index is kept
   */
  private static boolean namesItsRecoveryFilters(QueryHandlerContext context) {
    try {
      QueryHandlerEntry config = (QueryHandlerEntry) context.getContainer().getComponent(QueryHandlerEntry.class);
      return config.getParameterValue(QueryHandlerParams.PARAM_INDEX_RECOVERY_FILTER, null) != null;
    } catch (RuntimeException e) {
      LOG.warn("Could not read the configuration of the index {}: it is kept at its opening", context.getIndexDirectory(), e);
      return false;
    }
  }

  private static boolean lacksOperations(JCRIndexingServer server) {
    return server.dropped() || server.missingUpTo() != null;
  }

  /**
   * @return the entry of the cluster's coordinator, or null when it cannot be
   *         read or the coordinator does not say its name in time
   */
  private JCRIndexingServer coordinatorEntry() {
    try {
      Object name = clusterRpcService.executeCommandOnCoordinator(serverNameCommand, KeptIndexRecoveryFilter.COORDINATOR_ANSWER_MILLIS);
      return name == null ? null : serverEntry(name.toString());
    } catch (Exception e) {
      LOG.warn("Could not ask the cluster's coordinator its name", e);
      return null;
    }
  }

  private JCRIndexingServer serverEntry(String name) {
    try {
      return indexingQueueDAO.findServers().get(name);
    } catch (RuntimeException e) {
      LOG.warn("Could not read the entry of the server {} in the indexing queue", name, e);
      return null;
    }
  }

  // The engine copies the coordinator's index into an empty one
  private void takeWhatTheCoordinatorsCopyLacks(File directory) {
    JCRIndexingServer coordinator = coordinatorEntry();
    if (coordinator != null) {
      takeWhatItsSourceLacks(coordinator, directory.getAbsolutePath());
    } else if (missingUpTo != null) {
      // What the copy lacks is not known: what this node lacked stays
      indexLacksOperations = true;
    }
  }

  // A copy lacks what its source lacks
  private void takeWhatItsSourceLacks(JCRIndexingServer source, String index) {
    Long upTo = source.missingUpTo() == null ? purgedUpTo : source.missingUpTo();
    if (!lacksOperations(source) || upTo == null) {
      return;
    }
    if (missingUpTo == null || missingUpTo < upTo) {
      missingUpTo = upTo;
    }
    indexLacksOperations = true;
    LOG.error("The index {} is copied from a server whose index lacks indexing operations queued up to {}, purged from the queue:"
        + " it lacks them too", index, Instant.ofEpochMilli(upTo));
    try {
      saveThisServer();
    } catch (RuntimeException e) {
      LOG.warn("Could not write that this server's index lacks purged operations: the next write of its entry does", e);
    }
  }

  /**
   * @return true when the configuration lets a start copy the coordinator's index,
   *         which a node that is the coordinator does not do
   */
  private static boolean isCopiedFromTheCoordinator(QueryHandler handler) {
    QueryHandlerContext context = handler.getContext();
    return context.getRPCService() != null && context.isRecoveryFilterUsed() && context.getIndexRecovery() != null
        && !(handler instanceof SearchIndex searchIndex
            && !SearchIndex.INDEX_RECOVERY_MODE_FROM_COORDINATOR.equals(searchIndex.getIndexRecoveryMode()));
  }

  /**
   * @return true when the start copies another cluster node's index in place of
   *         an empty one, rather than rebuilding it
   */
  private static boolean copiesTheIndexOfAnotherServer(QueryHandler handler) {
    if (!isCopiedFromTheCoordinator(handler)) {
      return false;
    }
    try {
      return !handler.getContext().getRPCService().isCoordinator();
    } catch (RPCException e) {
      LOG.warn("The cluster's coordinator is not known: no index can be copied", e);
      return false;
    }
  }

  private void registerThisServer() {
    try {
      registerServer();
    } catch (RuntimeException e) {
      LOG.warn("Could not register this server with the indexing queue: a purge may not wait for it. Restart it once the"
          + " database answers", e);
    }
  }

  /**
   * Writes this node as seen now, after reading what the queue knew of it and
   * whether its index lacks purged operations
   */
  @ExoTransactional
  void registerServer() {
    indexingQueueDAO.lockPurge();
    JCRIndexingServer previous = indexingQueueDAO.findServers().get(clusterNodeName);
    JCRIndexPurgeEntity purge = indexingQueueDAO.findPurge();
    lastPassBeforeMissing = previous == null ? null : previous.lastPass();
    Calendar purged = purge.getPurgedUpTo();
    purgedUpTo = purged == null ? null : purged.getTimeInMillis();
    missingUpTo = null;
    if (lacksPurgedOperations(previous, purge.getPurgedUpToId())) {
      // What an earlier start did not replace is kept, unless the purge stopped
      // waiting for this node since
      missingUpTo = previous != null && !previous.dropped() && previous.missingUpTo() != null ?
                                                                                              previous.missingUpTo() :
                                                                                              purgedUpTo;
    }
    registered = true;
    indexingQueueDAO.saveServer(clusterNodeName,
                                new JCRIndexingServer(lastPassBeforeMissing,
                                                      currentTimeMillis(),
                                                      false,
                                                      statusFileOperationId(),
                                                      missingUpTo));
  }

  /**
   * The purge waits for every node it knows, so a node's index lacks purged
   * operations only when the purge stopped waiting for it, when an earlier start
   * did not replace it, or when it holds less than the node had written and than
   * was purged: an older index was put back
   */
  private boolean lacksPurgedOperations(JCRIndexingServer previous, long purgedUpToId) {
    Long held = statusFileOperationId();
    if (previous == null) {
      return held != null && held < purgedUpToId;
    }
    return previous.dropped() || previous.missingUpTo() != null
        || previous.applied() != null && held != null && held < Math.min(previous.applied(), purgedUpToId);
  }

  /**
   * @return the greatest operation id this node's index holds, as its status
   *         file says, or null
   */
  private Long statusFileOperationId() {
    String lastOperation = getLastExecutedOperation();
    return StringUtils.isBlank(lastOperation) ? null : Long.valueOf(lastOperation.split(";")[0].trim());
  }

  /**
   * Writes, hourly and at stop, that this node is there and since when its last
   * complete pass over the queue started
   */
  void writeThisServer(boolean atStop) {
    indexesOpened |= !atStop;
    long now = currentTimeMillis();
    if (!initialized || !atStop && now - lastServerWrite < SERVER_WRITE_PERIOD_MILLIS) {
      return;
    }
    try {
      JCRIndexingServer written = saveThisServer();
      // The setting service keeps a failed write to itself
      if (written != null && !written.equals(indexingQueueDAO.findServers().get(clusterNodeName))) {
        throw new IllegalStateException("The settings do not hold what was written");
      }
      lastServerWrite = now;
    } catch (RuntimeException e) {
      // The next run of the task, seconds later, writes again
      if (writeWarningTime == null || now - writeWarningTime >= SERVER_WRITE_PERIOD_MILLIS) {
        writeWarningTime = now;
        LOG.warn("Could not write this server's entry in the indexing queue. The purge stops waiting for a server not written for {} days",
                 absentServerDays,
                 e);
      }
    }
  }

  /**
   * @return the entry written, or null when the purge no longer waits for this
   *         node
   */
  @ExoTransactional
  JCRIndexingServer saveThisServer() {
    indexingQueueDAO.lockPurge();
    JCRIndexingServer saved = indexingQueueDAO.findServers().get(clusterNodeName);
    if (saved != null && saved.dropped()) {
      // Kept as it is: the next start reads it
      LOG.error("The purge of the indexing queue no longer waits for this server: its search index may lack operations."
          + " Restart it: its start replaces the index by the coordinator's, or logs how to restore it");
      return null;
    }
    // Nothing is missing once every index is open and none lacks operations: a
    // start stopped before may not have replaced a later index
    Long missing = indexLacksOperations || !indexesOpened ? missingUpTo : null;
    if (missing == null && !registered && saved != null) {
      // This start did not read what was missing: it cannot clear it
      missing = saved.missingUpTo();
    }
    long pass = lastCompletePass;
    Long lastPass = missing == null && pass > 0 ? Long.valueOf(pass) : saved == null ? null : saved.lastPass();
    JCRIndexingServer written = new JCRIndexingServer(lastPass, currentTimeMillis(), false, statusFileOperationId(), missing);
    indexingQueueDAO.saveServer(clusterNodeName, written);
    return written;
  }

  /**
   * One run of the purge, on the cluster's coordinator: stops waiting for the
   * servers not seen for the limit, then removes, by batches, the operations
   * older than the retention that every server it still waits for applied. Each
   * batch is its own transaction under the purge's lock, so the servers and the
   * marks it reads do not change before it removes the operations
   */
  void purgeQueue() {
    if (!purgeEnabled || !initialized || !isCoordinator()) {
      return;
    }
    computeCurrentContainer();
    Calendar before = Calendar.getInstance();
    before.setTimeInMillis(currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays));
    Long upToId = indexingQueueDAO.findGreatestIdQueuedBefore(before);
    if (upToId == null) {
      return;
    }
    dropAbsentServers(indexingQueueDAO.findNodeNames());
    long start = nanoTime();
    long afterId = 0;
    int purged = 0;
    PurgedBatch batch;
    do {
      batch = purgeBatch(before, afterId, upToId);
      afterId = batch.lastId();
      purged += batch.removed();
    } while (batch.read() == purgeBatchSize() && nanoTime() - start < PURGE_RUN_NANOS);
    if (purged > 0) {
      LOG.info("Purged {} operations queued more than {} days ago from the indexing queue", purged, retentionDays);
    }
  }

  int purgeBatchSize() {
    return PURGE_BATCH_SIZE;
  }

  private boolean isCoordinator() {
    try {
      return clusterRpcService != null && clusterRpcService.isCoordinator();
    } catch (RPCException e) {
      LOG.debug("The cluster's coordinator is not known yet", e);
      return false;
    }
  }

  /**
   * Starts the limit of a server known by its marks only, stops waiting for a
   * server not seen for the limit, and forgets a server it stopped waiting for
   * once no operation has its mark
   *
   * @param marked the names that have a mark in the queue
   */
  @ExoTransactional
  void dropAbsentServers(Set<String> marked) {
    indexingQueueDAO.lockPurge();
    Map<String, JCRIndexingServer> servers = indexingQueueDAO.findServers();
    long now = currentTimeMillis();
    marked.stream()
          .filter(name -> !servers.containsKey(name))
          .forEach(name -> indexingQueueDAO.saveServer(name, new JCRIndexingServer(null, now, false, null, null)));
    servers.forEach((name, server) -> {
      if (server.dropped()) {
        if (!marked.contains(name)) {
          indexingQueueDAO.removeServer(name);
        }
      } else if (!clusterNodeName.equals(name) && now - server.seen() > TimeUnit.DAYS.toMillis(absentServerDays)) {
        LOG.warn("The purge of the indexing queue no longer waits for the server {}, not seen since {}",
                 name,
                 Instant.ofEpochMilli(server.seen()));
        indexingQueueDAO.saveServer(name, server.drop());
      }
    });
  }

  @ExoTransactional
  PurgedBatch purgeBatch(Calendar before, long afterId, long upToId) {
    indexingQueueDAO.lockPurge();
    if (queuePurgingJobService.isShutdown()) {
      return new PurgedBatch(0, afterId, 0);
    }
    Set<String> awaited = indexingQueueDAO.findServers()
                                          .entrySet()
                                          .stream()
                                          .filter(server -> !server.getValue().dropped())
                                          .map(Map.Entry::getKey)
                                          .collect(Collectors.toCollection(HashSet::new));
    awaited.add(clusterNodeName);
    List<JCRIndexQueueEntity> operations = indexingQueueDAO.findOperationsQueuedBefore(before, afterId, upToId, purgeBatchSize());
    if (operations.isEmpty()) {
      return new PurgedBatch(0, afterId, 0);
    }
    List<JCRIndexQueueEntity> applied = operations.stream()
                                                  .filter(operation -> operation.getNodes().containsAll(awaited))
                                                  .toList();
    if (!applied.isEmpty()) {
      JCRIndexQueueEntity last = applied.get(applied.size() - 1);
      try {
        indexingQueueDAO.raisePurgedUpTo(last.getId(), last.getModificationDate());
        indexingQueueDAO.deleteOperations(applied.stream().map(JCRIndexQueueEntity::getId).toList());
      } catch (RuntimeException e) {
        // The transaction is committed even so, unless it can only roll back: a
        // delete that fails would keep the marks it removed
        entityManagerService.getEntityManager().getTransaction().setRollbackOnly();
        throw e;
      }
    }
    return new PurgedBatch(operations.size(), operations.get(operations.size() - 1).getId(), applied.size());
  }

  /**
   * {@inheritDoc} The index's marker names the cluster node whose queue marks
   * the index matches, an operation id up to which that node had applied every
   * operation, and the time it read that id: another node's marker came with a
   * copy of that node's index. The operations of the workspace, parent changes
   * included, then lose this node's marks and get them back only where the
   * other node applied them, up to that id and queued well before that time:
   * the queue gives this node back everything else. An unreadable marker gives
   * back every operation of the workspace, applied twice rather than lost. Each
   * batch of marks is its own transaction; when the marks cannot be taken, the
   * copied marker is kept beside the index directory, where only this node's
   * next start reads it, and the index's own marker is left unreadable, so that
   * a copy of the index meanwhile gives every operation back.
   */
  @Override
  public void registerWorkspaceIndex(String workspaceId, String indexDirectory, BooleanSupplier preparingACopy) {
    if (StringUtils.isBlank(workspaceId) || StringUtils.isBlank(indexDirectory)) {
      return;
    }
    File directory = new File(indexDirectory);
    File servedMarker = new File(directory, WORKSPACE_LAST_OPERATION_FILE_NAME);
    File pendingMarker = pendingMarkerFile(directory);
    // A copy made since then brought its own marker, which the pending one does
    // not describe
    File markerFile = pendingMarker.exists() && isMarkerPending(servedMarker) ? pendingMarker : servedMarker;
    if (markerFile.exists()) {
      try {
        takeTheMarksOfTheIndex(workspaceId, markerFile);
      } catch (Exception e) {
        LOG.error("Could not mark the queue operations of workspace '{}' as its index holds them: the next start marks them",
                  workspaceId,
                  e);
        keepTheMarkerForTheNextStart(markerFile, pendingMarker, servedMarker);
        return;
      }
    }
    deletePendingMarker(pendingMarker);
    WorkspaceIndex workspaceIndex = new WorkspaceIndex(directory, preparingACopy == null ? () -> false : preparingACopy);
    workspaceIndexes.put(workspaceId, workspaceIndex);
    writeWorkspaceMarkers(List.of(workspaceIndex));
  }

  /**
   * The copied marker of an index whose marks this node did not take, read by
   * this node's next start only: the file sits beside the index directory,
   * which another node can copy
   */
  static File pendingMarkerFile(File indexDirectory) {
    return new File(indexDirectory.getAbsoluteFile().getParentFile(),
                    indexDirectory.getName() + "-" + WORKSPACE_LAST_OPERATION_FILE_NAME);
  }

  private void keepTheMarkerForTheNextStart(File markerFile, File pendingMarker, File servedMarker) {
    try {
      if (!markerFile.equals(pendingMarker)) {
        Files.copy(markerFile.toPath(), pendingMarker.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
      // Unreadable: a copy of the index made before the next start gives every
      // operation back
      Files.writeString(servedMarker.toPath(), PENDING_MARKER_PREFIX + clusterNodeName);
    } catch (IOException e) {
      LOG.error("Could not keep the index marker {} for the next start", markerFile.getAbsolutePath(), e);
    }
  }

  /**
   * Whether the served marker is the one this node left when its marks failed:
   * another node's pending marker came with a copy, which this node's pending
   * marker does not describe
   */
  private boolean isMarkerPending(File servedMarker) {
    try {
      return servedMarker.exists()
          && (PENDING_MARKER_PREFIX + clusterNodeName).equals(Files.readString(servedMarker.toPath()));
    } catch (IOException e) {
      return false;
    }
  }

  private static void deletePendingMarker(File pendingMarker) {
    try {
      Files.deleteIfExists(pendingMarker.toPath());
    } catch (IOException e) {
      LOG.warn("Could not delete the index marker {} whose marks were taken", pendingMarker.getAbsolutePath(), e);
    }
  }

  /**
   * @return an operation id up to which this node applied every operation of
   *         the queue, or null when the queue cannot tell
   */
  Long appliedOperationIdBound() {
    try {
      checkStoredLastOperationId();
      long lastOperationId = localLastOperationId.get();
      Long lowestNotApplied = findLowestOperationIdNotApplied();
      return lowestNotApplied == null ? lastOperationId : Math.min(lastOperationId, lowestNotApplied - 1);
    } catch (Exception e) {
      LOG.warn("Could not read the lowest queue operation this node did not apply: the index markers stay as they are", e);
      return null;
    }
  }

  void takeTheMarksOfTheIndex(String workspaceId, File markerFile) {
    String[] marker = readWorkspaceMarker(markerFile);
    if (marker.length == 3 && clusterNodeName.equals(marker[1])) {
      // This node's own index
      return;
    }
    if (marker.length == 3) {
      JCRIndexingServer source = serverEntry(marker[1]);
      if (source != null) {
        takeWhatItsSourceLacks(source, "of workspace '" + workspaceId + "'");
      }
    }
    startMarkRemoval();
    try {
      moveTheMarksOfTheIndex(workspaceId, marker);
    } finally {
      endMarkRemoval();
    }
  }

  /**
   * Removes this node's marks from the operations of the workspace, then gives
   * them back where the node of the marker had applied them
   */
  private void moveTheMarksOfTheIndex(String workspaceId, String[] marker) {
    int unmarked = 0;
    int batchSize;
    do {
      batchSize = removeTheMarksOfABatch(workspaceId);
      unmarked += batchSize;
    } while (batchSize == batchNumber);
    if (marker.length != 3) {
      LOG.warn("The index of workspace '{}' has an unreadable marker: the {} queue operations this node applied are applied again",
               workspaceId,
               unmarked);
      return;
    }
    String indexNode = marker[1];
    long indexLastOperationId = Long.parseLong(marker[0]);
    Calendar queuedBefore = Calendar.getInstance();
    queuedBefore.setTimeInMillis(Long.parseLong(marker[2]) - IN_FLIGHT_OPERATION_MARGIN);
    int marked = 0;
    do {
      batchSize = takeBackTheMarksOfABatch(workspaceId, indexNode, indexLastOperationId, queuedBefore);
      marked += batchSize;
    } while (batchSize == batchNumber);
    LOG.info("The index of workspace '{}' was copied from cluster node '{}' up to queue operation {}: {} operations lost this node's mark, {} got it back",
             workspaceId,
             indexNode,
             indexLastOperationId,
             unmarked,
             marked);
  }

  @ExoTransactional
  int removeTheMarksOfABatch(String workspaceId) {
    // A purge must not remove an operation whose mark is being taken away
    indexingQueueDAO.lockPurge();
    List<JCRIndexQueueEntity> operations =
                                         indexingQueueDAO.findOperationsOfWorkspaceExecutedByClusterNode(workspaceId,
                                                                                                        clusterNodeName,
                                                                                                        batchNumber);
    operations.forEach(operation -> operation.removeNode(clusterNodeName));
    updateAndForget(operations);
    return operations.size();
  }

  /**
   * An operation whose id is below the other node's marker, but whose
   * transaction committed after the marker was written, was applied by that
   * node after its copy: the margin leaves the operations queued shortly before
   * the marker to the queue, which gives them back to this node. An operation
   * committed more than 10 minutes after its id was given escapes that margin:
   * when that node applies it, at its next read of the whole queue, after the
   * copy but before this node takes the marks, this node gets its mark without
   * its content.
   */
  @ExoTransactional
  int takeBackTheMarksOfABatch(String workspaceId, String indexNode, long indexLastOperationId, Calendar queuedBefore) {
    List<JCRIndexQueueEntity> operations =
                                         indexingQueueDAO.findOperationsOfWorkspaceExecutedByAnotherClusterNode(workspaceId,
                                                                                                               indexNode,
                                                                                                               clusterNodeName,
                                                                                                               indexLastOperationId,
                                                                                                               queuedBefore,
                                                                                                               batchNumber);
    operations.forEach(operation -> operation.addNode(clusterNodeName));
    updateAndForget(operations);
    return operations.size();
  }

  /**
   * Writes the operations and leaves them out of the persistence context, which
   * would otherwise hold every operation of the workspace's queue history
   */
  private void updateAndForget(List<JCRIndexQueueEntity> operations) {
    indexingQueueDAO.updateAll(operations);
    EntityManager entityManager = entityManagerService.getEntityManager();
    if (entityManager != null) {
      entityManager.flush();
      entityManager.clear();
    }
  }

  /**
   * @return the marker's last operation id, cluster node and time, or an empty
   *         array when the file does not hold them
   */
  private static String[] readWorkspaceMarker(File markerFile) {
    try {
      String[] marker = IOUtil.getFileContentAsString(markerFile).trim().split(";");
      if (marker.length == 3 && StringUtils.isNotBlank(marker[1]) && StringUtils.isNumeric(marker[0])
          && StringUtils.isNumeric(marker[2])) {
        return marker;
      }
    } catch (IOException e) {
      LOG.warn("Could not read the index marker {}", markerFile.getAbsolutePath(), e);
    }
    return new String[0];
  }

  /**
   * Writes in each directory the operation id up to which this node applied
   * every operation, and the time it read it, read before the id. A directory
   * whose index is being prepared for a copy keeps its marker: the copy is
   * made of the files flushed before this id was read, and this id can name
   * operations applied after that flush. Checked once the id is read, so that
   * a marker written while the copy starts names only operations applied
   * before the flush.
   */
  private void writeWorkspaceMarkers(Collection<WorkspaceIndex> indexes) {
    long markerTime = System.currentTimeMillis();
    Long markerId = appliedOperationIdBound();
    if (markerId == null) {
      return;
    }
    String content = markerId + ";" + clusterNodeName + ";" + markerTime;
    for (WorkspaceIndex index : indexes) {
      File directory = index.directory();
      if (!directory.isDirectory() || index.preparingACopy().getAsBoolean()) {
        continue;
      }
      try (FileOutputStream outputStream = new FileOutputStream(new File(directory, WORKSPACE_LAST_OPERATION_FILE_NAME))) {
        outputStream.write(content.getBytes());
      } catch (IOException e) {
        LOG.error("Could not write the index marker in {}", directory.getAbsolutePath(), e);
      }
    }
  }

  /**
   * Apply the changes coming from queue to JCR. The changes are identitifed by
   * JCR UUID and Operation type.
   * 
   * @param indexingQueueEntities {@link List} of {@link JCRIndexQueueEntity} to
   *          index
   * @throws Exception when an error happens while indexing the operation
   */
  @ExoTransactional
  public void applyIndexChangesOnJCR(List<JCRIndexQueueEntity> indexingQueueEntities) throws Exception { // NOSONAR
    if (indexingQueueEntities == null || indexingQueueEntities.isEmpty()) {
      return;
    }

    Map<String, List<JCRIndexQueueEntity>> opByWorkspace = convertEntitiesToMapByWorkspace(indexingQueueEntities);
    Map<String, Map<Boolean, Map<JCRIndexingOperationType, Set<String>>>> opByWorkspaceByType =
                                                                                              convertEntitiesToMapByWorkspaceByType(indexingQueueEntities);
    for (Map.Entry<String, Map<Boolean, Map<JCRIndexingOperationType, Set<String>>>> operationsByTypeEntry : opByWorkspaceByType.entrySet()) {
      String workspaceId = operationsByTypeEntry.getKey();
      SearchManager searchManager = getSearchManager(workspaceId);
      Map<Boolean, Map<JCRIndexingOperationType, Set<String>>> operationsByType = operationsByTypeEntry.getValue();

      Map<JCRIndexingOperationType, Set<String>> parentOpsByType = operationsByType.containsKey(true) ? operationsByType.get(true)
                                                                                                      : Collections.emptyMap();
      Map<JCRIndexingOperationType, Set<String>> opsByType = operationsByType.containsKey(false) ? operationsByType.get(false)
                                                                                                 : Collections.emptyMap();
      Set<String> parentAddedNodes = getJCRUUIDs(parentOpsByType, JCRIndexingOperationType.CREATE);
      Set<String> parentRemovedNodes = getJCRUUIDs(parentOpsByType, JCRIndexingOperationType.DELETE);

      Set<String> addedNodes = getJCRUUIDs(opsByType, JCRIndexingOperationType.CREATE);
      Set<String> removedNodes = getJCRUUIDs(opsByType, JCRIndexingOperationType.DELETE);
      if (LOG.isDebugEnabled()) {
        LOG.debug("APPLY index to JCR: '{}' parent create & '{}' parent remove & '{}' create & '{}' remove",
                  parentAddedNodes.size(),
                  parentRemovedNodes.size(),
                  addedNodes.size(),
                  removedNodes.size());
        for (String parentRemovedNode : parentRemovedNodes) {
          LOG.debug("-  APPLY index to JCR: parent delete UUID = {}", parentRemovedNode);
        }
        for (String removedNode : removedNodes) {
          LOG.debug("-  APPLY index to JCR: delete UUID = {}", removedNode);
        }
        for (String parentAddedNode : parentAddedNodes) {
          LOG.debug("+  APPLY index to JCR: parent create UUID = {}", parentAddedNode);
        }
        for (String addedNode : addedNodes) {
          LOG.debug("+  APPLY index to JCR: create UUID = {}", addedNode);
        }
      }

      ChangesHolder parentChanges = searchManager.getChanges(parentRemovedNodes, parentAddedNodes);
      ChangesHolder changes = searchManager.getChanges(removedNodes, addedNodes);

      searchManager.apply(parentChanges);
      searchManager.apply(changes);

      List<JCRIndexQueueEntity> operationsSucceeded = opByWorkspace.get(workspaceId);
      for (JCRIndexQueueEntity jcrIndexQueueEntity : operationsSucceeded) {
        jcrIndexQueueEntity.addNode(clusterNodeName);
        this.updateLastNewOperationId(jcrIndexQueueEntity.getId());
      }
      indexingQueueDAO.updateAll(operationsSucceeded);
    }
  }

  @ExoTransactional
  public List<JCRIndexQueueEntity> findNextOperations(int offset, int batchNumber) {
    return indexingQueueDAO.findAllOperationNotExecutedByClusterNode(offset, batchNumber, clusterNodeName, appliedUpTo());
  }

  @ExoTransactional
  public void index(String jcrUUID, String workspaceId, boolean parentChange) {
    if (isIndexingInCurrentThread()) {
      return;
    }
    checkIndexingArguments(jcrUUID, workspaceId);
    JCRIndexQueueEntity indexQueueEntity = addToIndexingQueue(jcrUUID,
                                                              workspaceId,
                                                              JCRIndexingOperationType.CREATE,
                                                              parentChange);
    updateLastNewOperationId(indexQueueEntity.getId());
  }

  @ExoTransactional
  public void reindex(String jcrUUID, String workspaceId, boolean parentChange) {
    if (isIndexingInCurrentThread()) {
      return;
    }
    checkIndexingArguments(jcrUUID, workspaceId);
    JCRIndexQueueEntity indexQueueEntity = addToIndexingQueue(jcrUUID,
                                                              workspaceId,
                                                              JCRIndexingOperationType.UPDATE,
                                                              parentChange);
    updateLastNewOperationId(indexQueueEntity.getId());
  }

  @ExoTransactional
  public void unindex(String jcrUUID, String workspaceId, boolean parentChange) {
    if (isIndexingInCurrentThread()) {
      return;
    }
    checkIndexingArguments(jcrUUID, workspaceId);
    JCRIndexQueueEntity indexQueueEntity = addToIndexingQueue(jcrUUID,
                                                              workspaceId,
                                                              JCRIndexingOperationType.DELETE,
                                                              parentChange);
    updateLastNewOperationId(indexQueueEntity.getId());
  }

  @ExoTransactional
  public void unindexAll(String workspaceId) {
    if (isIndexingInCurrentThread()) {
      return;
    }
    checkIndexingArgument("workspaceId", workspaceId);
    JCRIndexQueueEntity indexQueueEntity = addToIndexingQueue("-", workspaceId, JCRIndexingOperationType.DELETE_ALL, false);
    updateLastNewOperationId(indexQueueEntity.getId());
  }

  public void updateQueueSwitchStatusInFile() {
    try {
      String lastExecutedOperation = getLastExecutedOperation();
      if (StringUtils.isBlank(lastExecutedOperation)) {
        return;
      }

      String[] lastExecutedIdArray = lastExecutedOperation.split(";");
      String oldClusterNodeName = lastExecutedIdArray[1];
      String lastExecutedIdString = lastExecutedIdArray[0];
      if (!this.clusterNodeName.equals(oldClusterNodeName) && StringUtils.isNotBlank(lastExecutedIdString)) {
        LOG.debug("Start: Update Queue with last status because the indexes was manually copied");

        // If the last executed id was copied with index folder
        // from coordinator, the QUEUE has to be updated to reflect that
        // the current copied indexes are applied on currentClusterNode too
        // And operation id is less than id from file
        int proceededOperations;
        int totalProceededOperations = 0;
        long lastExecutedId = Long.parseLong(lastExecutedIdString);
        do {
          proceededOperations = markTheOperationsOfABatch(oldClusterNodeName, lastExecutedId);
          totalProceededOperations += proceededOperations;

          LOG.debug("Retrieved indexes update: {}", totalProceededOperations);
        } while (proceededOperations == batchNumber);

        LOG.debug("End: Update Queue with last status because the indexes was manually copied. Total indexes updates: {}",
                  totalProceededOperations);

        updateLastNewOperationId(lastExecutedId);
      }
    } catch (Exception e) {
      throw new IllegalStateException("Couldn't read file JCR queue indexing last operation id", e);
    }
  }

  /**
   * Marks, in one transaction, the next operations that the other node applied
   * and this node did not
   */
  @ExoTransactional
  public int markTheOperationsOfABatch(String oldClusterNodeName, long lastExecutedId) {
    List<JCRIndexQueueEntity> operations = indexingQueueDAO.findAllOperationExecutedByClusterNode(oldClusterNodeName,
                                                                                                 clusterNodeName,
                                                                                                 lastExecutedId,
                                                                                                 0,
                                                                                                 batchNumber);
    for (JCRIndexQueueEntity operation : operations) {
      operation.addNode(clusterNodeName);
    }
    indexingQueueDAO.updateAll(operations);
    return operations.size();
  }

  public String getLastExecutedOperation() {
    if (localLastOperationFile == null || !localLastOperationFile.exists()) {
      return null;
    }
    try {
      return IOUtil.getFileContentAsString(localLastOperationFile);
    } catch (IOException e) {
      LOG.error("An error occurred while retrieving last operation id from file", e);
      return null;
    }
  }

  public int getQueueProcessingPeriod() {
    return queueProcessingPeriod;
  }

  public synchronized void persistQueueOperations() {
    computeCurrentContainer();
    while (transientQueueToPersist.peek() != null) {
      TransientQueueEntrySet queueEntrySet = transientQueueToPersist.poll();
      Set<String> addedNodes = queueEntrySet.getAddedNodes();
      Set<String> parentAddedNodes = queueEntrySet.getParentAddedNodes();
      Set<String> removedNodes = queueEntrySet.getRemovedNodes();
      Set<String> parentRemovedNodes = queueEntrySet.getParentRemovedNodes();
      String workspaceId = queueEntrySet.getWorkspace();

      RequestLifeCycle.begin(entityManagerService);
      try {
        if (LOG.isDebugEnabled()) {
          LOG.debug("PUSH to queue index: '{}' parent create & '{}' parent remove & '{}' create & '{}' remove",
                    parentAddedNodes.size(),
                    parentRemovedNodes.size(),
                    addedNodes.size(),
                    removedNodes.size());
          for (String parentRemovedNode : parentRemovedNodes) {
            LOG.debug("-  PUSH to queue index: parent delete UUID = {}", parentRemovedNode);
          }
          for (String removedNode : removedNodes) {
            LOG.debug("-  PUSH to queue index: delete UUID = {}", removedNode);
          }
          for (String parentAddedNode : parentAddedNodes) {
            LOG.debug("+  PUSH to queue index: parent create UUID = {}", parentAddedNode);
          }
          for (String addedNode : addedNodes) {
            LOG.debug("+  PUSH to queue index: create UUID = {}", addedNode);
          }
        }

        for (String removeNodeUUID : parentRemovedNodes) {
          if (!parentAddedNodes.contains(removeNodeUUID)) {
            // 1. First step: This is not an update, the node is deleted, thus
            // delete all
            // previous indexing Operations relative to this UUID
            LOG.debug("Delete all previous indexing operations with JCR UUID '{}' since the node was deleted", removeNodeUUID);
            deleteOperationsOfARemovedNode(removeNodeUUID);
          }
          // 2. Second step: add a new entry in queue to requesting unindexing
          // this node with its parent
          unindex(removeNodeUUID, workspaceId, true);
        }
        for (String removeNodeUUID : removedNodes) {
          if (!addedNodes.contains(removeNodeUUID)) {
            // 1. First step: This is not an update, the node is deleted, thus
            // delete all
            // previous indexing Operations relative to this UUID
            LOG.debug("Delete all previous indexing operations with JCR UUID '{}' since the node was deleted", removeNodeUUID);
            deleteOperationsOfARemovedNode(removeNodeUUID);
          }
          // 2. Second step: add a new entry in queue to requesting unindexing
          // this node without a change on its parent
          unindex(removeNodeUUID, workspaceId, false);
        }

        for (String addedNodeUUID : parentAddedNodes) {
          index(addedNodeUUID, workspaceId, true);
        }
        for (String addedNodeUUID : addedNodes) {
          index(addedNodeUUID, workspaceId, false);
        }
      } catch (Exception e) {
        LOG.error("Error while applying changes", e);
      } finally {
        RequestLifeCycle.end();
      }
    }
  }

  /**
   * A purge can remove rows of the same node at the same time: the database then
   * ends one of the two transactions, and this one is tried once more
   */
  private void deleteOperationsOfARemovedNode(String jcrUUID) {
    try {
      indexingQueueDAO.deleteOperationsByJCRUUID(jcrUUID);
    } catch (RuntimeException e) {
      LOG.debug("The operations of the removed node '{}' are deleted again", jcrUUID, e);
      RequestLifeCycle.end();
      RequestLifeCycle.begin(entityManagerService);
      indexingQueueDAO.deleteOperationsByJCRUUID(jcrUUID);
    }
  }

  private void retrieveLastOperationIDFromCoordinator(QueryHandler handler, String indexDirPath) throws Exception { // NOSONAR
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();

    File indexDirFile = new File(indexDirPath);
    File lastOperationFile = new File(indexDirFile.getParentFile(), LAST_OPERATION_FILE_NAME);
    if (lastOperationFile.exists()) {
      // If last indexing operation already exists, we will not retrieve the
      // index folder of workspace from coordinator. In fact, the file could be
      // already retrieved from coordinator by another workspace initialization
      this.localLastOperationFile = lastOperationFile;
      return;
    }

    if (IndexReplacement.holdsAnIndexOfAWorkspace(indexDirFile.getParentFile())) {
      // The coordinator's file says what the coordinator's indexes hold, not
      // these ones: they can lack operations the coordinator applied, which the
      // queue gives back while it holds them. A server which applied no
      // operation yet has no file
      LOG.debug("The indexes of this server have no status file: the operations it did not apply stay in the queue");
      return;
    }

    if (!handler.getContext().isRecoveryFilterUsed() || handler.getContext().getIndexRecovery() == null) {
      // Can't retrieve from coordinator if RecoveryFilter is not configured
      return;
    }

    RPCService rpcService = handler.getContext().getRPCService();
    if (rpcService == null || rpcService.isCoordinator()) {
      // Can't retrieve from coordinator (master) if the started node is the
      // coordinator (master) itself
      return;
    }

    LOG.debug("Retriving last executed queue operation file from coordinator");
    // Retrieving only the file of last indexed operation
    InputStream indexFile = indexRecovery.getIndexFile("../" + LAST_OPERATION_FILE_NAME);
    try (FileOutputStream outputStream = new FileOutputStream(lastOperationFile)) {
      IOUtils.copy(indexFile, outputStream);
      outputStream.flush();
    }
  }

  void applyIndexChangesOnJCR() throws Exception {
    long passStart = currentTimeMillis();
    // Those added while this pass reads wait for the next one
    int awaitingThisPass = afterThePass.size();
    int offset = 0;
    int proceededOperations = 0;
    do {
      List<JCRIndexQueueEntity> indexingQueueEntities = findNextOperations(offset, batchNumber);
      proceededOperations = indexingQueueEntities.size();
      applyIndexChangesOnJCR(indexingQueueEntities);
      // Stops between two batches when the server stops: the operations left
      // stay in the queue for the next start
    } while (proceededOperations == batchNumber && !queueConsumingJobService.isShutdown());
    // A pass cut by the stop leaves the time of the last complete one
    if (proceededOperations < batchNumber) {
      lastCompletePass = passStart;
      for (; awaitingThisPass > 0; awaitingThisPass--) {
        dueTasks.add(afterThePass.poll());
      }
    }
  }

  void updateLastNewOperationId(final long id) {
    checkStoredLastOperationId();
    // Update it locally and let it be stored async in sheduled job
    this.localLastOperationId.getAndUpdate(value -> id > value ? id : value);
  }

  public void persistLastOperationId() {
    retrieveLocalLastOperationFile();
    if (this.localLastOperationFile == null) {
      LOG.error("JCR Index parent directory wasn't found. Can't save last indexed operation.");
      return;
    }

    checkStoredLastOperationId();
    long id = this.localLastOperationId.get();
    if (storedLastOperationId.get() >= id) {
      // No need to store again an id of index operation that was already
      // executed
      return;
    }

    LOG.debug("Persist last index operation id: {}", id);
    try (FileOutputStream outputStream = new FileOutputStream(this.localLastOperationFile)) {

      String fileContent = id + ";" + clusterNodeName;
      outputStream.write(fileContent.getBytes());
      outputStream.flush();

      this.storedLastOperationId.set(id);
      // A copy of a workspace's index brings its marker along, with the
      // operations the index holds
      if (!workspaceIndexes.isEmpty()) {
        writeWorkspaceMarkers(workspaceIndexes.values());
      }
    } catch (Exception e) {
      LOG.error("Error while writing last operation ID ", e);
    }
  }

  private void checkStoredLastOperationId() {
    if (this.localLastOperationId == null) {
      String lastExecutedOperation = getLastExecutedOperation();
      if (StringUtils.isNotBlank(lastExecutedOperation)) {
        String[] lastExecutedIdArray = lastExecutedOperation.split(";");
        String lastExecutedIdString = lastExecutedIdArray[0];
        this.localLastOperationId = new AtomicLong(Long.parseLong(lastExecutedIdString));
      } else {
        this.localLastOperationId = new AtomicLong(0);
      }
      this.storedLastOperationId.set(this.localLastOperationId.get());
    }
  }

  private JCRIndexQueueEntity addToIndexingQueue(String jcrUUID,
                                                 String workspaceId,
                                                 JCRIndexingOperationType operationType,
                                                 boolean parentChange) {
    if (operationType == null) {
      throw new IllegalArgumentException("Operation cannot be null");
    }
    JCRIndexQueueEntity indexingEntity = getIndexingEntity(jcrUUID, workspaceId, operationType, parentChange);
    indexingEntity = indexingQueueDAO.create(indexingEntity);
    return indexingEntity;
  }

  private boolean isIndexingInCurrentThread() {
    return this.isIndexingLocally.get() != null && this.isIndexingLocally.get();
  }

  private JCRIndexQueueEntity getIndexingEntity(String jcrUUID,
                                                String workspaceId,
                                                JCRIndexingOperationType operationType,
                                                boolean parentChange) {
    return new JCRIndexQueueEntity(jcrUUID, workspaceId, operationType, Calendar.getInstance(), parentChange, clusterNodeName);
  }

  private void retrieveLocalLastOperationFile() {
    if (this.localLastOperationFile != null) {
      return;
    }
    String workspaceIndexDirName = getSystemWorkspaceIndexDirectory();
    if (StringUtils.isBlank(workspaceIndexDirName)) {
      return;
    }
    File workspaceIndexFolder = new File(workspaceIndexDirName);
    File rootIndexFolder = workspaceIndexFolder.getParentFile();
    if (!rootIndexFolder.exists()) {
      rootIndexFolder.mkdirs();
    }
    this.localLastOperationFile = new File(rootIndexFolder, LAST_OPERATION_FILE_NAME);
  }

  private String getSystemWorkspaceIndexDirectory() {
    String indexDirName = null;
    try {
      ManageableRepository repository = repositoryService.getCurrentRepository();
      String systemWorkspaceName = repository.getConfiguration().getSystemWorkspaceName();
      WorkspaceContainerFacade workspaceContainer = repository.getWorkspaceContainer(systemWorkspaceName);
      WorkspaceEntry workspaceEntry = (WorkspaceEntry) workspaceContainer.getComponent(WorkspaceEntry.class);
      indexDirName = workspaceEntry.getQueryHandler().getParameterValue(QueryHandlerParams.PARAM_INDEX_DIR);
    } catch (Exception e) {
      LOG.error("Error while getting system workspace configuration");
    }
    return indexDirName;
  }

  private void checkIndexingArguments(String jcrUUID, String workspaceId) {
    checkIndexingArgument("workspaceId", workspaceId);
    checkIndexingArgument("jcrUUID", jcrUUID);
  }

  private void checkIndexingArgument(String name, String value) {
    if (StringUtils.isBlank(value)) {
      throw new IllegalArgumentException(name + " is null");
    }
  }

  private SearchManager getSearchManager(String workspaceId) throws RepositoryException {
    if (StringUtils.isBlank(workspaceId)) {
      throw new IllegalArgumentException("Workspace id is null");
    }
    if (!workspaceId.contains(getRepositoryName())) {
      throw new IllegalArgumentException("Workspace id '" + workspaceId + "' doesn't match pattern '" + getRepositoryName()
          + "_WORKSPACENAME' ");
    }
    String workspaceName = workspaceId.replace(getRepositoryName() + "_", "");

    WorkspaceContainerFacade workspaceContainer = repositoryService.getCurrentRepository().getWorkspaceContainer(workspaceName);
    if (workspaceContainer == null) {
      throw new IllegalStateException("Can't find workspace container with name " + workspaceName);
    }
    return (SearchManager) workspaceContainer.getComponent(SearchManager.class);
  }

  private String getRepositoryName() {
    if (this.repositoryName == null) {
      try {
        this.repositoryName = repositoryService.getConfig().getDefaultRepositoryName();
      } catch (Exception e) {
        throw new IllegalStateException("Can't get current repository name from repository service", e);
      }
    }
    return repositoryName;
  }

  private Set<String> getJCRUUIDs(Map<JCRIndexingOperationType, Set<String>> operationsByType,
                                  JCRIndexingOperationType operationType) {
    Set<String> nodesUUIDSet = operationsByType.containsKey(operationType) ? operationsByType.get(operationType) : null;
    if (nodesUUIDSet == null) {
      nodesUUIDSet = Collections.emptySet();
    }
    return nodesUUIDSet;
  }

  private Map<String, Map<Boolean, Map<JCRIndexingOperationType, Set<String>>>> convertEntitiesToMapByWorkspaceByType(List<JCRIndexQueueEntity> indexingQueueEntities) {
    return indexingQueueEntities.stream()
                                .collect(Collectors.groupingBy(JCRIndexQueueEntity::getWorkspace,
                                                               Collectors.groupingBy(JCRIndexQueueEntity::isParentChange,
                                                                                     Collectors.groupingBy(JCRIndexQueueEntity::getOperationType,
                                                                                                           Collectors.mapping(JCRIndexQueueEntity::getJcrUUID,
                                                                                                                              Collectors.toSet())))));
  }

  private Map<String, List<JCRIndexQueueEntity>> convertEntitiesToMapByWorkspace(List<JCRIndexQueueEntity> indexingQueueEntities) {
    return indexingQueueEntities.stream()
                                .collect(Collectors.groupingBy(JCRIndexQueueEntity::getWorkspace,
                                                               Collectors.toList()));
  }

  private void computeCurrentContainer() {
    if (container == null) {
      container = ExoContainerContext.getCurrentContainerIfPresent();
    }

    if (container instanceof RootContainer) {
      container = PortalContainer.getInstance();
    }
    ExoContainerContext.setCurrentContainer(container);
  }

  private void scheduleIndexTasks() {
    retrieveLocalLastOperationFile();
    checkStoredLastOperationId();

    // Job to index operations retrieved from queue and not indexed locally
    scheduleKeepingItsSchedule(queueConsumingJobService, "queue consumer", this::consumeQueue, queueProcessingPeriod);

    // Persist indexing operations made locally
    scheduleKeepingItsSchedule(queueProducingJobService,
                               "queue producer",
                               this::persistQueueOperations,
                               queueProcessingPeriod);

    // Persist last executed operation id when changed, then this server's entry
    scheduleKeepingItsSchedule(filePersisterThread, "last operation id persister", this::persistLastOperationId, 10);
    scheduleKeepingItsSchedule(filePersisterThread, "indexing queue server write", () -> writeThisServer(false), 10);

    scheduleHourly(queuePurgingJobService, "queue purge", this::purgeQueue);
  }

  /**
   * One run of the queue consumer's task: moves the reads' lower bound, then
   * applies the operations of the queue
   */
  void consumeQueue() {
    if (indexingOperationIsRunning.get()) {
      LOG.debug("Previous QUEUE indexing processing task is always executing, skip this execution");
      return;
    }
    computeCurrentContainer();
    if (initialized) {
      moveAppliedUpTo();
    }
    if (queueConsumingJobService.isShutdown()) {
      // stop() did not wait for the move: no pass after it
      return;
    }
    RequestLifeCycle.begin(entityManagerService);
    // Set once nothing before the try can throw, so that the finally always clears it
    indexingOperationIsRunning.set(true);
    try {
      LOG.debug("Running JCR Index from DB QUEUE Task");
      processIndexingQueue();
    } catch (Exception e) {
      LOG.error("Error while Running JCR nodes indexing operation", e);
    } finally {
      indexingOperationIsRunning.set(false);
      RequestLifeCycle.end();
    }
    // Outside the service's lock, which saves, a start and the stop wait for:
    // a task may wait for the coordinator
    for (Runnable task = dueTasks.poll(); task != null && !queueConsumingJobService.isShutdown(); task = dueTasks.poll()) {
      task.run();
    }
  }

  /**
   * Schedules a task at a fixed rate, starting now, through
   * {@link #keepingItsSchedule(String, Runnable)}, so that an error in one run
   * does not cancel the next ones.
   *
   * @param executor the executor that runs the task
   * @param name the task's name, for the log
   * @param task the task
   * @param periodInSeconds the period between two runs, in seconds
   */
  void scheduleKeepingItsSchedule(ScheduledExecutorService executor, String name, Runnable task, long periodInSeconds) {
    executor.scheduleAtFixedRate(keepingItsSchedule(name, task), 0, periodInSeconds, TimeUnit.SECONDS);
  }

  /**
   * Schedules a task every hour from one hour after now, keeping its schedule
   * after an error
   */
  void scheduleHourly(ScheduledExecutorService executor, String name, Runnable task) {
    executor.scheduleAtFixedRate(keepingItsSchedule(name, task), PURGE_PERIOD_HOURS, PURGE_PERIOD_HOURS, TimeUnit.HOURS);
  }

  private record WorkspaceIndex(File directory, BooleanSupplier preparingACopy) {
  }

}
