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

import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.jcr.RepositoryException;

import org.apache.commons.io.FileUtils;
import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Version;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;
import org.slf4j.LoggerFactory;

import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.PortalContainer;
import org.exoplatform.container.RootContainer.PortalContainerPostInitTask;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.document.DocumentReaderService;
import org.exoplatform.services.jcr.RepositoryService;
import org.exoplatform.services.jcr.config.QueryHandlerEntry;
import org.exoplatform.services.jcr.config.QueryHandlerParams;
import org.exoplatform.services.jcr.config.RepositoryEntry;
import org.exoplatform.services.jcr.config.RepositoryServiceConfiguration;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.core.ManageableRepository;
import org.exoplatform.services.jcr.core.WorkspaceContainerFacade;
import org.exoplatform.services.jcr.dataflow.ItemDataConsumer;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.ext.BaseStandaloneTest;
import org.exoplatform.services.jcr.ext.index.persistent.JCRIndexingOperationType;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingQueueDAO;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingServer;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingService;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexPurgeEntity;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;
import org.exoplatform.services.jcr.ext.index.persistent.filter.KeptIndexRecoveryFilter;
import org.exoplatform.services.jcr.impl.core.NamespaceRegistryImpl;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.IndexerIoMode;
import org.exoplatform.services.jcr.impl.core.query.IndexerIoModeHandler;
import org.exoplatform.services.jcr.impl.core.query.IndexingTree;
import org.exoplatform.services.jcr.impl.core.query.QueryHandler;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.DocNumberRecoveryFilter;
import org.exoplatform.services.jcr.impl.core.query.lucene.FieldNames;
import org.exoplatform.services.jcr.impl.core.query.lucene.IndexInfos;
import org.exoplatform.services.jcr.impl.core.query.lucene.MultiIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;

/**
 * The queue's operations older than the retention are purged once every server
 * the queue knows applied them, a server not seen for the limit apart. A server
 * whose index lacks purged operations replaces it by a copy of another server's,
 * or keeps it when no complete copy can be made.
 */
public class JCRIndexingServicePurgeTest extends BaseStandaloneTest {

  private static final String     THIS_NODE  = "ClusterNodeName";

  private static final String     OTHER_NODE = "other";

  private JCRIndexingQueueDAOImpl indexingQueueDAO;

  private EntityManagerService    entityManagerService;

  // The real DAO, whose calls the tests count and interrupt
  private JCRIndexingQueueDAO     dao;

  private RPCService              rpcService;

  // The index folders, and the status file of the node beside them
  private File                    indexes;

  // The service's clock, the machine's when null
  private Long                    clock;

  private long                    nanos;

  private long                    nanoStep;

  private int                     batchSize  = 500;

  // The name the cluster's coordinator answers, none when null
  private String                  coordinator;

  // The document count of the coordinator's index
  private int                     documentCount;

  private SearchManager           searchManager;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    indexingQueueDAO = ExoContainerContext.getService(JCRIndexingQueueDAOImpl.class);
    entityManagerService = ExoContainerContext.getService(EntityManagerService.class);
    emptyTheQueue();
    indexes = Files.createTempDirectory("purged-indexes").toFile();
    dao = mock(JCRIndexingQueueDAO.class, delegatesTo(indexingQueueDAO));
    rpcService = mock(RPCService.class);
    when(rpcService.isCoordinator()).thenReturn(true);
    coordinator = OTHER_NODE;
    documentCount = 1;
    searchManager = mock(SearchManager.class);
    when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
    Answer<Object> coordinatorAnswers = invocation -> {
      RemoteCommand command = invocation.getArgument(0);
      if (command.getId().startsWith(DocNumberRecoveryFilter.class.getName())) {
        return Integer.valueOf(documentCount);
      }
      if ("failing".equals(coordinator)) {
        throw new RPCException("The coordinator left");
      }
      return coordinator;
    };
    // The engine asks its count with the cluster's default timeout, the service
    // the coordinator's name with its own
    when(rpcService.executeCommandOnCoordinator(any(RemoteCommand.class), eq(true))).thenAnswer(coordinatorAnswers);
    when(rpcService.executeCommandOnCoordinator(any(RemoteCommand.class), anyLong())).thenAnswer(coordinatorAnswers);
  }

  @Override
  protected void tearDown() throws Exception {
    emptyTheQueue();
    FileUtils.deleteDirectory(indexes);
    super.tearDown();
  }

  // What a server does with its index at its start

  public void testAServerStoppedTenDaysKeepsItsIndex() throws Exception {
    // The purge waited for it: what was removed, its index holds
    purged(100);
    server(THIS_NODE, daysAgo(10), daysAgo(10), false);
    lastOperation(200, THIS_NODE);
    File index = index("ws");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("own", list(index));
  }

  public void testARestoredIndexIsReplacedByACopy() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(1), daysAgo(1), false, 150L, null);
    // As a backup restored with its status file
    lastOperation(99, THIS_NODE);
    File index = index("ws");
    // Left by a replacement that could not remove them
    File former = new File(indexes, index.getName() + ".former-index/former");
    File partial = new File(indexes, index.getName() + ".index-copy/partial");
    assertTrue(former.mkdirs());
    assertTrue(partial.mkdirs());
    QueryHandler handler = copying(index);
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();
    JCRIndexingServiceImpl service = starting();
    assertEquals(Long.valueOf(99), servers().get(THIS_NODE).applied());
    lastOperation(101, THIS_NODE);

    service.replaceIndexBehindThePurge(handler);
    service.writeThisServer(false);
    service.stop();

    assertEquals("copy", list(index));
    assertFalse(new File(index, "partial").exists());
    assertFalse(new File(indexes, index.getName() + ".index-copy").exists());
    assertFalse(new File(indexes, index.getName() + ".former-index").exists());
    assertEquals(Long.valueOf(101), servers().get(THIS_NODE).applied());
    verify(indexRecovery).checkIndexReady(30000);
    InOrder order = inOrder(indexRecovery);
    order.verify(indexRecovery).setIndexOffline();
    order.verify(indexRecovery).getIndexFolderInZip();
    order.verify(indexRecovery).setIndexOnline();
    assertNull(servers().get(THIS_NODE).missingUpTo());
  }

  public void testAServerNeverKnownBelowThePurgeReplacesItsIndex() throws Exception {
    purged(100);
    // As the folder of a server of another name
    lastOperation(99, "former-name");
    File index = index("ws");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("copy", list(index));
  }

  public void testAKilledServerKeepsItsIndex() throws Exception {
    purged(100);
    // Its status file is written every 10 seconds, its entry hourly: after a kill,
    // the file is below what it marked, not below what it had written
    server(THIS_NODE, daysAgo(10), daysAgo(10), false, 90L, null);
    lastOperation(95, THIS_NODE);
    File index = index("ws");
    QueryHandler handler = copying(index);

    starting().replaceIndexBehindThePurge(handler);

    assertEquals("own", list(index));
    verify(handler.getContext().getIndexRecovery(), never()).checkIndexReady(anyLong());
    assertEquals(Long.valueOf(95), servers().get(THIS_NODE).applied());
  }

  public void testAnIndexThatHoldsTheGreatestPurgedIdIsKept() throws Exception {
    purged(100);
    lastOperation(100, THIS_NODE);
    File index = index("ws");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("own", list(index));
  }

  public void testAServerNoLongerAwaitedReplacesItsIndex() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    lastOperation(200, THIS_NODE);
    File index = index("ws");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("copy", list(index));
  }

  public void testARefusedCopyKeepsTheIndexUntilALaterStartCopies() throws Exception {
    purged(100);
    long lastPass = daysAgo(40);
    server(THIS_NODE, lastPass, daysAgo(40), true);
    lastOperation(200, THIS_NODE);
    File index = index("ws");
    QueryHandler handler = copying(index);
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();
    when(indexRecovery.checkIndexReady(anyLong())).thenReturn(false);
    ListAppender<ILoggingEvent> log = log();
    JCRIndexingServiceImpl service = starting();

    service.replaceIndexBehindThePurge(handler);
    service.processIndexingQueue();
    service.writeThisServer(false);
    service.stop();

    assertEquals("own", list(index));
    verify(indexRecovery, never()).setIndexOffline();
    String error = errors(log);
    long upTo = purge().getPurgedUpTo().getTimeInMillis();
    assertTrue(error, error.contains("from " + Instant.ofEpochMilli(lastPass) + " to " + Instant.ofEpochMilli(upTo)));
    // Still lacking them at the next start, from the same last pass
    assertEquals(Long.valueOf(upTo), servers().get(THIS_NODE).missingUpTo());
    assertEquals(Long.valueOf(lastPass), servers().get(THIS_NODE).lastPass());

    JCRIndexingServiceImpl next = starting();
    next.replaceIndexBehindThePurge(copying(index));
    next.writeThisServer(false);
    next.stop();

    assertEquals("copy", list(index));
    assertNull(servers().get(THIS_NODE).missingUpTo());
  }

  public void testACopyCutShortKeepsTheIndex() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    QueryHandler handler = copying(index);
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();
    byte[] copy = copyOfAnIndex();
    // The transfer ends as a whole one would, after the first file: its second
    // file's header starts at the second local header signature
    when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(Arrays.copyOf(copy, secondEntry(copy))));
    ListAppender<ILoggingEvent> log = log();

    starting().replaceIndexBehindThePurge(handler);

    assertEquals("own", list(index));
    assertFalse(new File(indexes, index.getName() + ".index-copy").exists());
    verify(indexRecovery).setIndexOnline();
    assertTrue(errors(log).contains("lacks indexing operations"));
  }

  public void testATransferThatFailsKeepsTheIndexAndPutsTheOtherBackOnline() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    QueryHandler handler = copying(index);
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();
    when(indexRecovery.getIndexFolderInZip()).thenThrow(new RepositoryException("The coordinator left"));

    starting().replaceIndexBehindThePurge(handler);

    assertEquals("own", list(index));
    verify(indexRecovery).setIndexOnline();
  }

  public void testACopyThatHoldsNoIndexKeepsTheIndex() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    QueryHandler handler = copying(index);
    ByteArrayOutputStream markerOnly = new ByteArrayOutputStream();
    try (ZipOutputStream archive = new ZipOutputStream(markerOnly)) {
      archive.putNextEntry(new ZipEntry(JCRIndexingServiceImpl.WORKSPACE_LAST_OPERATION_FILE_NAME));
    }
    when(handler.getContext().getIndexRecovery().getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(markerOnly.toByteArray()));

    starting().replaceIndexBehindThePurge(handler);

    assertEquals("own", list(index));
  }

  public void testACopyThatLacksWhatItsListNamesKeepsTheIndex() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    // A merge of the coordinator ended while it packed: the list names an index
    // whose folder is absent or still empty; or the archive holds no list
    Map<String, byte[]> copies = Map.of("absent", archive(List.of("copy", "merged"), List.of("copy"), List.of()),
                                        "empty", archive(List.of("copy", "merged"), List.of("copy"), List.of("merged")),
                                        "no-list", archive(null, List.of("copy"), List.of()));
    for (Map.Entry<String, byte[]> copy : copies.entrySet()) {
      File index = index(copy.getKey());
      QueryHandler handler = copying(index);
      when(handler.getContext().getIndexRecovery().getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(copy.getValue()));
      ListAppender<ILoggingEvent> log = log();

      starting().replaceIndexBehindThePurge(handler);

      assertEquals(copy.getKey(), "own", list(index));
      assertFalse(copy.getKey(), new File(indexes, index.getName() + ".index-copy").exists());
      assertTrue(copy.getKey(), errors(log).contains("lacks indexing operations"));
    }
  }

  public void testTheErrorOffersACopyOnlyWhereTheConfigurationMakesOne() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    QueryHandler handler = copying(index("ws"));
    when(handler.getContext().getIndexRecovery().checkIndexReady(anyLong())).thenReturn(false);
    ListAppender<ILoggingEvent> log = log();

    starting().replaceIndexBehindThePurge(handler);

    assertTrue(errors(log), errors(log).contains("to copy that index"));

    SearchIndex fromIndexing = mock(SearchIndex.class);
    QueryHandlerContext context = handler(index("from-indexing")).getContext();
    when(fromIndexing.getContext()).thenReturn(context);
    when(fromIndexing.getIndexRecoveryMode()).thenReturn(SearchIndex.INDEX_RECOVERY_MODE_FROM_INDEXING);
    log = log();

    starting().replaceIndexBehindThePurge(fromIndexing);

    assertTrue(errors(log), errors(log).contains("copies no other server's index"));
    assertFalse(errors(log), errors(log).contains("to copy that index"));
  }

  public void testAFolderThatCannotBeMovedKeepsTheIndex() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    QueryHandler handler = copying(index);
    IndexRecovery indexRecovery = handler.getContext().getIndexRecovery();
    // Once the copy is there, a folder holds the name the index would take
    File held = new File(indexes, index.getName() + ".former-index/held");
    doAnswer(invocation -> held.mkdirs()).when(indexRecovery).setIndexOnline();
    ListAppender<ILoggingEvent> log = log();

    starting().replaceIndexBehindThePurge(handler);

    assertEquals("own", list(index));
    assertFalse(new File(indexes, index.getName() + ".index-copy").exists());
    assertTrue(errors(log).contains("lacks indexing operations"));
  }

  public void testAFormerIndexThatCannotBeRemovedDoesNotStopTheStart() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    File former = new File(indexes.getCanonicalFile(), index.getName() + ".former-index");
    QueryHandler handler = copying(index);
    ListAppender<ILoggingEvent> log = log();
    JCRIndexingServiceImpl service = starting();

    try (MockedStatic<DirectoryHelper> folders = mockStatic(DirectoryHelper.class, invocation -> {
      if ("removeDirectory".equals(invocation.getMethod().getName()) && former.equals(invocation.getArgument(0))) {
        // What a folder that cannot be listed throws
        throw new NullPointerException();
      }
      return invocation.callRealMethod();
    })) {
      service.replaceIndexBehindThePurge(handler);
    }
    service.writeThisServer(false);

    assertEquals("copy", list(index));
    assertTrue(former.exists());
    assertEquals("", errors(log));
    assertNull(servers().get(THIS_NODE).missingUpTo());
  }

  public void testACopyIsNeverMadeOverALeftoverThatCannotBeRemoved() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    File copy = new File(indexes.getCanonicalFile(), index.getName() + ".index-copy");
    assertTrue(new File(copy, "leftover").mkdirs());
    QueryHandler handler = copying(index);
    JCRIndexingServiceImpl service = starting();

    try (MockedStatic<DirectoryHelper> folders = mockStatic(DirectoryHelper.class, invocation -> {
      if ("removeDirectory".equals(invocation.getMethod().getName()) && copy.equals(invocation.getArgument(0))) {
        throw new IOException("Refused");
      }
      return invocation.callRealMethod();
    })) {
      service.replaceIndexBehindThePurge(handler);
    }

    assertEquals("own", list(index));
    assertEquals(List.of("leftover"), List.of(copy.list()));
  }

  public void testAnIndexThatTwoRefusedRenamesLeftAsideIsPutBackByTheNextStart() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    File place = index.getCanonicalFile();
    File copy = new File(indexes, index.getName() + ".index-copy");
    File former = new File(indexes, index.getName() + ".former-index");
    QueryHandler handler = copying(index);
    ListAppender<ILoggingEvent> log = log();
    JCRIndexingServiceImpl service = starting();

    // Neither the copy nor the former index can take the place
    try (MockedStatic<IndexReplacement> replacement = mockStatic(IndexReplacement.class, invocation -> {
      if ("move".equals(invocation.getMethod().getName()) && place.equals(invocation.getArgument(1))) {
        throw new IOException("Refused");
      }
      return invocation.callRealMethod();
    })) {
      service.replaceIndexBehindThePurge(handler);
    }

    assertFalse(index.exists());
    assertEquals("copy", list(copy));
    assertEquals("own", list(former));
    assertTrue(errors(log).contains("are beside it"));
    assertFalse(errors(log).contains("lacks indexing operations"));

    when(rpcService.isCoordinator()).thenReturn(true);
    service(params()).replaceIndexBehindThePurge(handler(index));

    assertEquals("copy", list(index));
    assertFalse(copy.exists());
    assertFalse(former.exists());
  }

  public void testAFormerIndexLeftAloneIsPutBack() throws Exception {
    File index = new File(indexes, "cut");
    File former = new File(indexes, "cut.former-index");
    Files.createDirectory(former.toPath());
    Files.writeString(new File(former, "indexes").toPath(), "own");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("own", list(index));
    assertFalse(former.exists());
  }

  public void testAStartWithAnIndexRemovesWhatAReplacementLeft() throws Exception {
    File index = index("ws");
    File former = new File(indexes, index.getName() + ".former-index");
    File copy = new File(indexes, index.getName() + ".index-copy");
    assertTrue(new File(former, "segment").mkdirs());
    assertTrue(new File(copy, "segment").mkdirs());

    starting().replaceIndexBehindThePurge(handler(index));

    assertEquals("own", list(index));
    assertFalse(former.exists());
    assertFalse(copy.exists());
  }

  public void testAReplacementCutBetweenItsRenamesIsEnded() throws Exception {
    File index = new File(indexes, "cut");
    File copy = new File(indexes, "cut.index-copy");
    File replaced = new File(indexes, "cut.former-index");
    Files.createDirectory(copy.toPath());
    Files.writeString(new File(copy, "indexes").toPath(), "copy");
    Files.createDirectory(replaced.toPath());
    Files.writeString(new File(replaced, "indexes").toPath(), "own");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("copy", list(index));
    assertFalse(copy.exists());
    assertFalse(replaced.exists());
  }

  public void testAStartStoppedBeforeItsTasksRunKeepsWhatIsMissing() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    JCRIndexingServiceImpl service = starting();

    service.replaceIndexBehindThePurge(copying(index));
    // Stopped while a later workspace's index is still to open
    service.stop();

    assertEquals("copy", list(index));
    assertEquals(Long.valueOf(purge().getPurgedUpTo().getTimeInMillis()), servers().get(THIS_NODE).missingUpTo());
  }

  public void testAServerStillBehindKeepsTheDateOfWhatItLacks() throws Exception {
    purged(100);
    long missing = daysAgo(20);
    server(THIS_NODE, daysAgo(21), daysAgo(1), false, 200L, missing);

    starting();

    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());

    server(THIS_NODE, daysAgo(21), daysAgo(1), true, 200L, missing);
    starting();

    // No longer waited for since: it lacks up to what was purged by now
    assertEquals(Long.valueOf(purge().getPurgedUpTo().getTimeInMillis()), servers().get(THIS_NODE).missingUpTo());
  }

  public void testAServerThatCannotCopyAnotherIndexKeepsItsOwn() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File alone = index("alone");
    File noRecovery = index("no-recovery");
    File reindexing = index("from-indexing");
    File noRpc = index("no-rpc");
    // A complete index to copy: only the reason of each case stands in the way
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    JCRIndexingServiceImpl service = starting();

    when(rpcService.isCoordinator()).thenReturn(true);
    service.replaceIndexBehindThePurge(handler(alone));
    when(rpcService.isCoordinator()).thenReturn(false);
    QueryHandler withoutRecovery = handler(noRecovery);
    when(withoutRecovery.getContext().isRecoveryFilterUsed()).thenReturn(false);
    service.replaceIndexBehindThePurge(withoutRecovery);
    SearchIndex fromIndexing = mock(SearchIndex.class);
    QueryHandlerContext context = handler(reindexing).getContext();
    when(fromIndexing.getContext()).thenReturn(context);
    when(fromIndexing.getIndexRecoveryMode()).thenReturn(SearchIndex.INDEX_RECOVERY_MODE_FROM_INDEXING);
    service.replaceIndexBehindThePurge(fromIndexing);
    QueryHandler withoutRpc = handler(noRpc);
    when(withoutRpc.getContext().getRPCService()).thenReturn(null);
    service.replaceIndexBehindThePurge(withoutRpc);

    assertEquals("own", list(alone));
    assertEquals("own", list(noRecovery));
    assertEquals("own", list(reindexing));
    assertEquals("own", list(noRpc));
  }

  public void testTheCoordinatorsEmptyIndexIsBuiltAndLacksNothing() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File empty = Files.createTempDirectory(indexes.toPath(), "empty").toFile();
    ListAppender<ILoggingEvent> log = log();
    coordinator = THIS_NODE;
    JCRIndexingServiceImpl service = service(params());

    service.replaceIndexBehindThePurge(handler(empty));
    service.writeThisServer(false);

    assertNull(servers().get(THIS_NODE).missingUpTo());
    assertEquals("", errors(log));
  }

  public void testNothingPurgedKeepsEveryIndex() throws Exception {
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");

    starting().replaceIndexBehindThePurge(copying(index));

    assertEquals("own", list(index));
  }

  public void testAnEmptyIndexFolderIsLeftToTheEngine() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File missing = new File(indexes, "missing");
    File empty = Files.createTempDirectory(indexes.toPath(), "empty").toFile();
    File markerOnly = Files.createTempDirectory(indexes.toPath(), "marker-only").toFile();
    File marker = new File(markerOnly, JCRIndexingServiceImpl.WORKSPACE_LAST_OPERATION_FILE_NAME);
    Files.writeString(marker.toPath(), "1;" + OTHER_NODE + ";1");
    JCRIndexingServiceImpl service = starting();

    service.replaceIndexBehindThePurge(copying(missing));
    service.replaceIndexBehindThePurge(copying(empty));
    service.replaceIndexBehindThePurge(copying(markerOnly));
    service.writeThisServer(false);
    service.stop();

    assertTrue(empty.exists());
    assertTrue(marker.exists());
    // The engine copies or builds them: they lack nothing
    assertNull(servers().get(THIS_NODE).missingUpTo());
  }

  public void testTheServerIsRegisteredAsItStarts() throws Exception {
    server(THIS_NODE, daysAgo(9), daysAgo(20), true);
    long before = System.currentTimeMillis();

    service(params());

    JCRIndexingServer entry = servers().get(THIS_NODE);
    assertFalse(entry.dropped());
    assertTrue(entry.seen() >= before);
    assertNotNull(entry.lastPass());
  }

  public void testAServerIsKnownBeforeItMarksTheQueue() throws Exception {
    lastOperation(1, OTHER_NODE);

    service(params());

    InOrder order = inOrder(dao);
    order.verify(dao).saveServer(eq(THIS_NODE), any());
    order.verify(dao).findAllOperationExecutedByClusterNode(any(), any(), anyLong(), anyInt(), anyInt());
  }

  public void testAnIndexWithNoStatusFileGetsBackWhatItsServerDidNotApply() throws Exception {
    // Added on the coordinator while this server, which had applied nothing yet, was stopped
    JCRIndexQueueEntity missed = operation(System.currentTimeMillis(), OTHER_NODE, OTHER_NODE);
    index("ws");

    JCRIndexingServiceImpl service = startingBesideACoordinatorAt(missed.getId() + 1);

    assertEquals(0, markedByThisNode());
    assertFalse(new File(indexes, JCRIndexingServiceImpl.LAST_OPERATION_FILE_NAME).exists());
    assertEquals(List.of(missed.getId()),
                 inRequest(() -> service.findNextOperations(0, 10).stream().map(JCRIndexQueueEntity::getId).toList()));
  }

  public void testAServerWithNoIndexTakesTheStatusOfTheCoordinatorsCopy() throws Exception {
    JCRIndexQueueEntity copied = operation(System.currentTimeMillis(), OTHER_NODE, OTHER_NODE);
    // Its folder holds no index: the engine copies the coordinator's
    Files.createDirectory(new File(indexes, "ws").toPath());

    startingBesideACoordinatorAt(copied.getId() + 1);

    assertEquals(1, markedByThisNode());
    assertEquals((copied.getId() + 1) + ";" + OTHER_NODE,
                 Files.readString(new File(indexes, JCRIndexingServiceImpl.LAST_OPERATION_FILE_NAME).toPath()));
  }

  // The purge

  public void testThePurgeRemovesTheOldOperationsEveryServerApplied() throws Exception {
    long older = daysAgo(9);
    server(OTHER_NODE, null, System.currentTimeMillis(), false);
    JCRIndexQueueEntity applied = operation(older, THIS_NODE, OTHER_NODE);
    JCRIndexQueueEntity newestApplied = operation(daysAgo(8), OTHER_NODE, THIS_NODE);
    JCRIndexQueueEntity missedByTheOther = operation(older, THIS_NODE);
    JCRIndexQueueEntity missedByThisOne = operation(older, OTHER_NODE);
    JCRIndexQueueEntity recent = operation(daysAgo(6), THIS_NODE, OTHER_NODE);

    service(params()).purgeQueue();

    assertEquals(Set.of(missedByTheOther.getId(), missedByThisOne.getId(), recent.getId()), remaining());
    JCRIndexPurgeEntity purge = purge();
    assertEquals(newestApplied.getId(), purge.getPurgedUpToId());
    assertEquals(newestApplied.getModificationDate().getTimeInMillis(), purge.getPurgedUpTo().getTimeInMillis());
    verify(dao).deleteOperations(List.of(applied.getId(), newestApplied.getId()));
  }

  public void testThePurgeWaitsForAStoppedServer() throws Exception {
    server(OTHER_NODE, daysAgo(29), daysAgo(29), false);
    JCRIndexQueueEntity missed = operation(daysAgo(9), THIS_NODE);

    service(params()).purgeQueue();

    assertEquals(Set.of(missed.getId()), remaining());
  }

  public void testAServerNotSeenForTheLimitIsNoLongerAwaited() throws Exception {
    long away = daysAgo(31);
    server(OTHER_NODE, away, away, false, 5L, null);
    operation(daysAgo(9), THIS_NODE);
    JCRIndexQueueEntity recent = operation(daysAgo(6), THIS_NODE, OTHER_NODE);

    service(params()).purgeQueue();

    assertEquals(Set.of(recent.getId()), remaining());
    assertEquals(new JCRIndexingServer(away, away, true, 5L, null), servers().get(OTHER_NODE));
  }

  public void testADroppedServerIsForgottenOnceNoOperationHasItsMark() throws Exception {
    server(OTHER_NODE, daysAgo(31), daysAgo(31), true);
    operation(daysAgo(9), THIS_NODE);

    service(params()).purgeQueue();

    assertFalse(servers().containsKey(OTHER_NODE));
  }

  public void testADroppedServerIsRememberedWhileAnOperationHasItsMark() throws Exception {
    server(OTHER_NODE, daysAgo(31), daysAgo(31), true);
    operation(daysAgo(6), THIS_NODE, OTHER_NODE);
    operation(daysAgo(9), THIS_NODE);

    service(params()).purgeQueue();

    assertTrue(servers().get(OTHER_NODE).dropped());
  }

  public void testTheLimitForAnAbsentServerIsSet() throws Exception {
    server(OTHER_NODE, daysAgo(11), daysAgo(11), false);
    server("third", daysAgo(9), daysAgo(9), false);
    operation(daysAgo(9), THIS_NODE);

    service(params("queue.absent.server.days", "10")).purgeQueue();

    assertTrue(servers().get(OTHER_NODE).dropped());
    assertFalse(servers().get("third").dropped());
  }

  public void testAnAbsentServerLimitBelowTheRetentionIsRaisedToIt() throws Exception {
    server(OTHER_NODE, daysAgo(3), daysAgo(3), false);
    operation(daysAgo(9), THIS_NODE);

    service(params("queue.absent.server.days", "1")).purgeQueue();

    assertFalse(servers().get(OTHER_NODE).dropped());
  }

  public void testAServerKnownByItsMarksOnlyIsAwaitedFromWhenThePurgeSawIt() throws Exception {
    // A server that never wrote an entry: it has not started since the upgrade
    operation(daysAgo(9), THIS_NODE, "upgraded-later");
    JCRIndexQueueEntity missed = operation(daysAgo(9), THIS_NODE);
    JCRIndexQueueEntity recent = operation(daysAgo(6), THIS_NODE, "upgraded-later");
    JCRIndexingServiceImpl service = service(params());

    service.purgeQueue();

    assertEquals(Set.of(missed.getId(), recent.getId()), remaining());
    assertNull(servers().get("upgraded-later").lastPass());

    clock = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(31);
    service.purgeQueue();

    assertTrue(remaining().isEmpty());
    assertTrue(servers().get("upgraded-later").dropped());
  }

  public void testThisServerIsAwaitedEvenWithoutItsEntry() throws Exception {
    server(OTHER_NODE, null, System.currentTimeMillis(), false);
    JCRIndexQueueEntity missed = operation(daysAgo(9), OTHER_NODE);
    JCRIndexingServiceImpl service = service(params());
    inRequest(() -> {
      indexingQueueDAO.removeServer(THIS_NODE);
      return null;
    });

    service.purgeQueue();

    assertEquals(Set.of(missed.getId()), remaining());
  }

  public void testTheCoordinatorNeverStopsWaitingForItself() throws Exception {
    server(OTHER_NODE, null, System.currentTimeMillis(), false);
    JCRIndexQueueEntity missed = operation(daysAgo(9), OTHER_NODE);
    JCRIndexingServiceImpl service = service(params());
    clock = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(31);

    service.purgeQueue();

    assertEquals(Set.of(missed.getId()), remaining());
    assertFalse(servers().get(THIS_NODE).dropped());
  }

  public void testOnlyTheCoordinatorPurges() throws Exception {
    JCRIndexQueueEntity applied = operation(daysAgo(9), THIS_NODE);
    JCRIndexingServiceImpl service = service(params());
    when(rpcService.isCoordinator()).thenReturn(false);

    service.purgeQueue();

    assertEquals(Set.of(applied.getId()), remaining());
  }

  public void testASwitchedOffPurgeRemovesNothing() throws Exception {
    JCRIndexQueueEntity applied = operation(daysAgo(9), THIS_NODE);

    service(params("queue.purge.enabled", "false")).purgeQueue();

    assertEquals(Set.of(applied.getId()), remaining());
  }

  public void testTheRetentionIsSetInDays() throws Exception {
    JCRIndexQueueEntity twoDaysOld = operation(daysAgo(2), THIS_NODE);

    service(params()).purgeQueue();
    service(params("queue.retention.days", "0")).purgeQueue();
    service(params("queue.retention.days", "one")).purgeQueue();
    assertEquals(Set.of(twoDaysOld.getId()), remaining());

    service(params("queue.retention.days", "1")).purgeQueue();
    assertTrue(remaining().isEmpty());
  }

  public void testThePurgeGoesThroughTheQueueBatchByBatch() throws Exception {
    batchSize = 2;
    server(OTHER_NODE, null, System.currentTimeMillis(), false);
    List<Long> kept = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      operation(daysAgo(9), THIS_NODE, OTHER_NODE);
      kept.add(operation(daysAgo(9), THIS_NODE).getId());
    }

    service(params()).purgeQueue();

    assertEquals(Set.copyOf(kept), remaining());
    verify(dao, times(3)).deleteOperations(any());
  }

  public void testAPurgeCutInTheMiddleIsDoneByTheNextRun() throws Exception {
    JCRIndexQueueEntity applied = operation(daysAgo(9), THIS_NODE);
    JCRIndexingServiceImpl service = service(params());
    doThrow(new IllegalStateException("cut")).when(dao).deleteOperations(any());
    try {
      service.purgeQueue();
      fail("The run should have been cut");
    } catch (IllegalStateException e) {
      // As the scheduled task logs it
    }
    assertEquals(Set.of(applied.getId()), remaining());

    doAnswer(invocation -> {
      indexingQueueDAO.deleteOperations(invocation.getArgument(0));
      return null;
    }).when(dao).deleteOperations(any());
    service.purgeQueue();

    assertTrue(remaining().isEmpty());
  }

  public void testTheStopEndsThePurgeRunAfterItsBatch() throws Exception {
    batchSize = 1;
    operation(daysAgo(9), THIS_NODE);
    JCRIndexQueueEntity second = operation(daysAgo(9), THIS_NODE);
    JCRIndexingServiceImpl service = service(params());
    doAnswer(invocation -> {
      indexingQueueDAO.deleteOperations(invocation.getArgument(0));
      service.stop();
      return null;
    }).when(dao).deleteOperations(any());

    service.purgeQueue();

    assertEquals(Set.of(second.getId()), remaining());
  }

  public void testNoDeletionStartsOnceTheStopBegan() throws Exception {
    JCRIndexQueueEntity applied = operation(daysAgo(9), THIS_NODE);
    JCRIndexingServiceImpl service = service(params());
    service.stop();

    service.purgeQueue();

    assertEquals(Set.of(applied.getId()), remaining());
  }

  public void testAFailedDeleteRemovesNothing() throws Exception {
    JCRIndexQueueEntity first = operation(daysAgo(8), OTHER_NODE, THIS_NODE);
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    JCRIndexingServiceImpl service = service(params());
    // The delete of the marks passes, the delete of the rows waits too long for a
    // lock: the database ends the statement only, not the transaction
    doAnswer(invocation -> {
      entityManagerService.getEntityManager()
                          .createNativeQuery("DELETE FROM JCR_INDEXING_QUEUE_NODES WHERE INDEXING_QUEUE_ID = ?1")
                          .setParameter(1, first.getId())
                          .executeUpdate();
      throw new LockTimeoutException("Lock wait timeout exceeded");
    }).when(dao).deleteOperations(any());

    assertThrows(LockTimeoutException.class, service::purgeQueue);

    assertEquals(Set.of(OTHER_NODE, THIS_NODE),
                 inRequest(() -> Set.copyOf(indexingQueueDAO.find(first.getId()).getNodes())));
    assertEquals(0, purge().getPurgedUpToId());
  }

  public void testADeleteThatAPurgeEndsIsTriedAgain() throws Exception {
    JCRIndexQueueEntity removed = operation(daysAgo(1), THIS_NODE);
    JCRIndexQueueEntity parentRemoved = operation(daysAgo(1), THIS_NODE);
    JCRIndexingServiceImpl service = service(params());
    Set<String> ended = new HashSet<>();
    // Each delete is ended once, as the loser of a deadlock with a purge
    doAnswer(invocation -> {
      String uuid = invocation.getArgument(0);
      if (ended.add(uuid)) {
        throw new PessimisticLockException("Deadlock found when trying to get lock");
      }
      indexingQueueDAO.deleteOperationsByJCRUUID(uuid);
      return null;
    }).when(dao).deleteOperationsByJCRUUID(any());
    service.applyIndexChangesOnQueue(Set.of(removed.getJcrUUID()),
                                     Set.of(),
                                     Set.of(parentRemoved.getJcrUUID()),
                                     Set.of(),
                                     "ws");

    service.persistQueueOperations();

    Set<Long> remaining = remaining();
    assertFalse(remaining.contains(removed.getId()));
    assertFalse(remaining.contains(parentRemoved.getId()));
    // Both removals are queued
    assertEquals(2, remaining.size());
  }

  public void testAPurgeRunEndsAfterTenMinutes() throws Exception {
    batchSize = 1;
    nanoStep = TimeUnit.MINUTES.toNanos(6);
    operation(daysAgo(9), THIS_NODE);
    operation(daysAgo(9), THIS_NODE);
    JCRIndexQueueEntity third = operation(daysAgo(9), THIS_NODE);

    service(params()).purgeQueue();

    assertEquals(Set.of(third.getId()), remaining());
  }

  public void testTheMarksAreTakenAwayUnderThePurgeLock() throws Exception {
    JCRIndexingServiceImpl service = service(params());
    clearInvocations(dao);

    service.removeTheMarksOfABatch("ws");

    InOrder order = inOrder(dao);
    order.verify(dao).lockPurge();
    order.verify(dao).findOperationsOfWorkspaceExecutedByClusterNode("ws", THIS_NODE, 100);
  }

  public void testAPurgeBatchWaitsForTheServerTakingItsMarks() throws Exception {
    server(OTHER_NODE, null, System.currentTimeMillis(), false);
    JCRIndexQueueEntity operation = operation(daysAgo(9), THIS_NODE, OTHER_NODE);
    JCRIndexingServiceImpl service = service(params());
    ExoContainer container = ExoContainerContext.getCurrentContainer();
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch purgeStarted = new CountDownLatch(1);
    ExecutorService threads = Executors.newFixedThreadPool(2);
    try {
      Future<?> server = threads.submit(() -> {
        ExoContainerContext.setCurrentContainer(container);
        RequestLifeCycle.begin(entityManagerService);
        try {
          EntityManager entityManager = entityManagerService.getEntityManager();
          entityManager.getTransaction().begin();
          indexingQueueDAO.lockPurge();
          locked.countDown();
          purgeStarted.await();
          // A purge that does not wait for the lock removes the operation meanwhile
          Thread.sleep(2000);
          entityManager.find(JCRIndexQueueEntity.class, operation.getId()).removeNode(OTHER_NODE);
          entityManager.getTransaction().commit();
        } finally {
          RequestLifeCycle.end();
        }
        return null;
      });
      assertTrue(locked.await(30, TimeUnit.SECONDS));
      Future<?> purge = threads.submit(() -> {
        ExoContainerContext.setCurrentContainer(container);
        purgeStarted.countDown();
        service.purgeBatch(calendar(daysAgo(7)), 0, operation.getId());
        return null;
      });
      server.get(30, TimeUnit.SECONDS);
      purge.get(30, TimeUnit.SECONDS);
    } finally {
      threads.shutdownNow();
    }

    assertEquals(Set.of(operation.getId()), remaining());
  }

  // What a server writes of itself

  public void testTheServerIsWrittenHourlyAndAtStop() throws Exception {
    clock = System.currentTimeMillis();
    JCRIndexingServiceImpl service = service(params());
    long start = clock;
    clock = start + 1;
    service.writeThisServer(false);
    assertEquals(start + 1, servers().get(THIS_NODE).seen());

    clock = start + TimeUnit.MINUTES.toMillis(59);
    service.writeThisServer(false);
    assertEquals(start + 1, servers().get(THIS_NODE).seen());

    clock = start + 1 + TimeUnit.HOURS.toMillis(1);
    service.writeThisServer(false);
    assertEquals(clock.longValue(), servers().get(THIS_NODE).seen());

    clock += 1;
    long pass = clock;
    service.processIndexingQueue();
    clock += 1;
    service.stop();
    assertEquals(clock.longValue(), servers().get(THIS_NODE).seen());
    assertEquals(Long.valueOf(pass), servers().get(THIS_NODE).lastPass());
  }

  public void testTheScheduledPersisterKeepsTheServerSeen() throws Exception {
    ExoContainerContext containerContext = mock(ExoContainerContext.class);
    PortalContainer portalContainer = mock(PortalContainer.class);
    when(containerContext.getContainer()).thenReturn(portalContainer);
    List<PortalContainerPostInitTask> initTasks = new ArrayList<>();
    Map<String, Runnable> tasks = new HashMap<>();
    clock = System.currentTimeMillis();
    JCRIndexingServiceImpl service = new JCRIndexingServiceImpl(containerContext,
                                                                entityManagerService,
                                                                repositoryOfTheIndexes(),
                                                                dao,
                                                                params()) {
      @Override
      long currentTimeMillis() {
        return clock;
      }

      @Override
      void addInitTask(PortalContainer container, PortalContainerPostInitTask task) {
        initTasks.add(task);
      }

      @Override
      void scheduleKeepingItsSchedule(ScheduledExecutorService executor,
                                      String name,
                                      Runnable task,
                                      long periodInSeconds) {
        tasks.put(name, task);
      }

      @Override
      void scheduleHourly(ScheduledExecutorService executor, String name, Runnable task) {
        // The purge is not run
      }
    };
    service.init(handler(new File(indexes, "system")), mock(QueryHandlerEntry.class));
    service.start();
    initTasks.get(0).execute(null, portalContainer);
    clock += TimeUnit.HOURS.toMillis(2);

    tasks.get("indexing queue server write").run();

    assertEquals(clock.longValue(), servers().get(THIS_NODE).seen());
  }

  public void testSettingsNotWritableDoNotStopTheServer() throws Exception {
    clock = System.currentTimeMillis();
    JCRIndexingServiceImpl service = service(params());
    doThrow(new IllegalStateException("The database is restarting")).when(dao).saveServer(any(), any());
    clock += 1;

    service.writeThisServer(false);

    doAnswer(invocation -> {
      indexingQueueDAO.saveServer(invocation.getArgument(0), invocation.getArgument(1));
      return null;
    }).when(dao).saveServer(any(), any());
    clock += 1;
    service.writeThisServer(false);
    assertEquals(clock.longValue(), servers().get(THIS_NODE).seen());

    doThrow(new IllegalStateException("The database is restarting")).when(dao).saveServer(any(), any());
    service.stop();
  }

  public void testAServerNoLongerAwaitedStaysSoUntilItRestarts() throws Exception {
    clock = System.currentTimeMillis();
    JCRIndexingServiceImpl service = service(params());
    server(THIS_NODE, daysAgo(31), daysAgo(31), true);
    clock += 1;

    service.writeThisServer(true);

    assertTrue(servers().get(THIS_NODE).dropped());
  }

  public void testAPassCutByTheStopIsNotRecorded() throws Exception {
    operation(daysAgo(1), OTHER_NODE);
    operation(daysAgo(1), OTHER_NODE);
    JCRIndexingServiceImpl cut = new JCRIndexingServiceImpl(null,
                                                            entityManagerService,
                                                            repositoryOfTheIndexes(),
                                                            dao,
                                                            params("batch.number", "1")) {
      @Override
      public void applyIndexChangesOnJCR(List<JCRIndexQueueEntity> operations) {
        stop();
      }
    };
    cut.init(handler(new File(indexes, "system")), mock(QueryHandlerEntry.class));

    cut.applyIndexChangesOnJCR();
    cut.writeThisServer(true);

    assertNull(servers().get(THIS_NODE).lastPass());
  }

  // The queue's marks of a status file from another server

  public void testTheMarksOfACopiedStatusFileAreCommittedBatchByBatch() throws Exception {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      ids.add(operation(daysAgo(1), OTHER_NODE).getId());
    }
    long copiedUpTo = ids.get(4) + 1;
    JCRIndexingServiceImpl batchByTwo = new JCRIndexingServiceImpl(null,
                                                                   entityManagerService,
                                                                   mock(RepositoryService.class),
                                                                   dao,
                                                                   params("batch.number", "2")) {
      @Override
      public String getLastExecutedOperation() {
        return copiedUpTo + ";" + OTHER_NODE;
      }
    };
    ExoContainer container = ExoContainerContext.getCurrentContainer();
    ExecutorService otherServer = Executors.newSingleThreadExecutor();
    int[] batches = { 0 };
    long[] committed = { -1 };
    doAnswer(invocation -> {
      if (++batches[0] == 3) {
        // What another connection reads while the third batch runs
        committed[0] = otherServer.submit(() -> {
          ExoContainerContext.setCurrentContainer(container);
          return markedByThisNode();
        }).get(10, TimeUnit.SECONDS);
        throw new IllegalStateException("A batch that fails");
      }
      return indexingQueueDAO.findAllOperationExecutedByClusterNode(invocation.getArgument(0),
                                                                    invocation.getArgument(1),
                                                                    invocation.getArgument(2),
                                                                    invocation.getArgument(3),
                                                                    invocation.getArgument(4));
    }).when(dao).findAllOperationExecutedByClusterNode(any(), any(), anyLong(), anyInt(),
                                                       anyInt());

    try {
      batchByTwo.updateQueueSwitchStatusInFile();
      fail("The third batch fails");
    } catch (IllegalStateException e) {
      // The start fails, the batches committed stay
    } finally {
      otherServer.shutdownNow();
    }

    assertEquals(4, committed[0]);
  }

  public void testAnIndexIsNotReplacedByOneThatLacksOperations() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    server(OTHER_NODE, daysAgo(40), daysAgo(1), false, 200L, daysAgo(8));
    File lacking = index("lacking");
    QueryHandler handler = copying(lacking);
    starting().replaceIndexBehindThePurge(handler);
    verify(handler.getContext().getIndexRecovery(), never()).checkIndexReady(anyLong());

    // Nor by one the purge no longer waits for
    server(OTHER_NODE, daysAgo(40), daysAgo(40), true);
    File dropped = index("dropped");
    starting().replaceIndexBehindThePurge(copying(dropped));

    // Nor by one of a server the queue does not know
    coordinator = "unknown";
    File unknown = index("unknown");
    starting().replaceIndexBehindThePurge(handler(unknown));

    assertEquals("own", list(lacking));
    assertEquals("own", list(dropped));
    assertEquals("own", list(unknown));
  }

  public void testACopyOfAnIndexThatLacksOperationsIsSaidToLackThemToo() throws Exception {
    purged(100);
    long missing = daysAgo(9);
    server(OTHER_NODE, daysAgo(40), daysAgo(1), false, 200L, missing);
    File empty = Files.createTempDirectory(indexes.toPath(), "empty").toFile();
    JCRIndexingServiceImpl service = starting();
    ListAppender<ILoggingEvent> log = log();

    // The engine copies the coordinator's index into the empty one
    service.replaceIndexBehindThePurge(copying(empty));

    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());
    assertTrue(errors(log).contains("it lacks them too"));
    service.writeThisServer(false);
    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());

    // A copy of a complete index ends it
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    JCRIndexingServiceImpl next = starting();
    next.replaceIndexBehindThePurge(copying(empty));
    next.writeThisServer(false);
    assertNull(servers().get(THIS_NODE).missingUpTo());
  }

  public void testACopyFromAServerThatDoesNotAnswerKeepsWhatWasMissing() throws Exception {
    purged(100);
    long missing = daysAgo(20);
    server(THIS_NODE, daysAgo(21), daysAgo(1), false, 200L, missing);
    coordinator = null;
    File empty = Files.createTempDirectory(indexes.toPath(), "empty").toFile();
    JCRIndexingServiceImpl service = starting();

    service.replaceIndexBehindThePurge(handler(empty));
    service.writeThisServer(false);

    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());
  }

  public void testACoordinatorThatNeverAnswersIsUnknown() throws Exception {
    purged(100);
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File index = index("ws");
    QueryHandler handler = copying(index);
    // As the cluster's group request: a call with a time limit ends after it,
    // one without never returns, which fails the test here
    doAnswer(invocation -> {
      throw new AssertionError("A call which waits for ever");
    }).when(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), eq(true));
    doAnswer(invocation -> {
      assertTrue("A call which waits for ever", (long) invocation.getArgument(1) > 0);
      throw new RPCException("Replication timeout");
    }).when(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), anyLong());
    ListAppender<ILoggingEvent> log = log();
    JCRIndexingServiceImpl service = starting();

    service.replaceIndexBehindThePurge(handler);
    service.writeThisServer(false);

    assertEquals("own", list(index));
    assertTrue(errors(log).contains("lacks indexing operations"));
    assertNotNull(servers().get(THIS_NODE).missingUpTo());
    verify(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), eq(TimeUnit.SECONDS.toMillis(30)));
  }

  public void testAMarkerOfAServerThatLacksOperationsSaysTheCopyLacksThem() throws Exception {
    purged(100);
    long missing = daysAgo(8);
    server(OTHER_NODE, daysAgo(40), daysAgo(1), false, 200L, missing);
    File index = index("ws");
    Files.writeString(new File(index, JCRIndexingServiceImpl.WORKSPACE_LAST_OPERATION_FILE_NAME).toPath(),
                      "50;" + OTHER_NODE + ";" + System.currentTimeMillis());
    JCRIndexingServiceImpl service = starting();

    service.registerWorkspaceIndex("ws", index.getAbsolutePath(), () -> false);

    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());
  }

  // A is back after the limit, alone; B, which holds everything, joins it; then A
  // starts again while B runs
  public void testAServerThatLacksOperationsNeverHandsItsIndexOn() throws Exception {
    purged(100);
    File folderOfA = indexes;
    File folderOfB = Files.createTempDirectory(folderOfA.toPath(), "b").toFile();
    server(THIS_NODE, daysAgo(40), daysAgo(40), true);
    File indexOfA = index("ws");
    coordinator = THIS_NODE;
    JCRIndexingServiceImpl a = service(params());
    a.replaceIndexBehindThePurge(handler(indexOfA));
    assertEquals("own", list(indexOfA));

    indexes = folderOfB;
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    File indexOfB = index("ws");
    when(rpcService.isCoordinator()).thenReturn(false);
    JCRIndexingServiceImpl b = service(paramsOf(OTHER_NODE));
    b.replaceIndexBehindThePurge(handler(indexOfB));
    b.writeThisServer(false);
    assertNull(servers().get(OTHER_NODE).missingUpTo());

    a.stop();
    indexes = folderOfA;
    coordinator = OTHER_NODE;
    JCRIndexingServiceImpl again = starting();
    again.replaceIndexBehindThePurge(copying(indexOfA));
    again.writeThisServer(false);

    assertEquals("copy", list(indexOfA));
    assertNull(servers().get(THIS_NODE).missingUpTo());
    assertNull(servers().get(OTHER_NODE).missingUpTo());
    b.stop();
    again.stop();
  }

  public void testAServerAnswersItsNameToTheOthersUntilItStops() throws Throwable {
    JCRIndexingServiceImpl service = starting();
    ArgumentCaptor<RemoteCommand> command = ArgumentCaptor.forClass(RemoteCommand.class);
    verify(rpcService, atLeastOnce()).registerCommand(command.capture());

    assertEquals(THIS_NODE, command.getValue().execute(new Serializable[0]));
    service.stop();

    verify(rpcService).unregisterCommand(command.getValue());
  }

  public void testARegistrationThatFailsKeepsWhatIsMissing() throws Exception {
    purged(100);
    long lastPass = daysAgo(21);
    long missing = daysAgo(20);
    server(THIS_NODE, lastPass, daysAgo(1), false, 200L, missing);
    doThrow(new PessimisticLockException()).doAnswer(invocation -> {
      indexingQueueDAO.lockPurge();
      return null;
    }).when(dao).lockPurge();
    JCRIndexingServiceImpl service = starting();

    service.writeThisServer(false);

    assertEquals(Long.valueOf(missing), servers().get(THIS_NODE).missingUpTo());
    assertEquals(Long.valueOf(lastPass), servers().get(THIS_NODE).lastPass());
  }

  public void testAWriteThatTheSettingsLoseIsTriedAgainAndToldOnceAnHour() throws Exception {
    clock = System.currentTimeMillis();
    JCRIndexingServiceImpl service = starting();
    ListAppender<ILoggingEvent> log = log();
    service.writeThisServer(false);
    clock += TimeUnit.SECONDS.toMillis(10);
    service.writeThisServer(false);
    // The registration and one write
    verify(dao, times(2)).saveServer(eq(THIS_NODE), any());
    assertEquals(0, lostWrites(log));

    // The setting service keeps a failed write to itself
    doNothing().when(dao).saveServer(eq(THIS_NODE), any());
    clock += TimeUnit.HOURS.toMillis(1);
    service.writeThisServer(false);
    clock += TimeUnit.SECONDS.toMillis(10);
    service.writeThisServer(false);
    verify(dao, times(4)).saveServer(eq(THIS_NODE), any());
    assertEquals(1, lostWrites(log));

    clock += TimeUnit.HOURS.toMillis(1);
    service.writeThisServer(false);
    assertEquals(2, lostWrites(log));
  }

  // The same stories with a real search index, which the engine's filters decide
  // to replace or not at its opening

  public void testAServerKeepsItsIndexWhateverTheDocumentCounts() throws Exception {
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    documentCount = 999;
    // A count asked at the start would wait for ever: here it fails the test
    doAnswer(invocation -> {
      throw new AssertionError("A call which waits for ever");
    }).when(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), eq(true));
    inRequest(() -> indexingQueueDAO.create(new JCRIndexQueueEntity("node",
                                                                    "repository_ws",
                                                                    JCRIndexingOperationType.DELETE,
                                                                    calendar(daysAgo(1)),
                                                                    false,
                                                                    OTHER_NODE)));
    IndexRecovery indexRecovery = refusingRecovery();
    JCRIndexingServiceImpl service = starting();
    SearchIndex index = searchIndex(service, indexRecovery);
    doAnswer(invocation -> {
      Set<String> removed = invocation.getArgument(0);
      // The engine takes no empty set of changes
      if (!removed.isEmpty()) {
        index.updateNodes(removed.iterator(), Collections.emptyIterator());
      }
      return null;
    }).when(searchManager).getChanges(any(), any());

    service.replaceIndexBehindThePurge(index);
    index.init();
    try {
      assertEquals(1, documents(index));
      verify(indexRecovery, never()).checkIndexReady(anyLong());
      // What it lacks comes from the queue
      service.processIndexingQueue();
      assertEquals(0, documents(index));
    } finally {
      index.close();
    }
    // The count stays answered to the servers that ask for it
    ArgumentCaptor<RemoteCommand> commands = ArgumentCaptor.forClass(RemoteCommand.class);
    verify(rpcService, times(2)).registerCommand(commands.capture());
    assertTrue(commands.getAllValues()
                       .stream()
                       .anyMatch(command -> command.getId().startsWith(DocNumberRecoveryFilter.class.getName())));

    // Nor does a coordinator which fails, or a service which cannot be asked, stop the start
    coordinator = "failing";
    assertEquals(1, documentsAfterOpening(searchIndex(service, refusingRecovery()), service));
    SearchIndex unasked = searchIndex(service, refusingRecovery());
    when(unasked.getContext().getContainer().getComponent(JCRIndexingService.class)).thenReturn(null);
    assertEquals(1, documentsAfterOpening(unasked, service));
  }

  public void testTheDocumentCountsAreLoggedAfterAPassOnly() throws Exception {
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    // Without a time limit the call would wait for ever: here it fails
    doAnswer(invocation -> {
      throw new AssertionError("A call which waits for ever");
    }).when(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), eq(true));
    JCRIndexingServiceImpl service = starting();

    documentCount = 999;
    List<String> warnings = warningsAfterTwoPasses(service);
    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0), warnings.get(0).contains(indexes.getName()));
    assertTrue(warnings.get(0), warnings.get(0).contains("holds 1 documents, the coordinator's 999"));
    assertTrue(warnings.get(0), warnings.get(0).contains("stop this server, remove this folder and start it"));
    assertTrue(warnings.get(0), warnings.get(0).endsWith("to copy the coordinator's index"));

    documentCount = 1;
    assertEquals(List.of(), warningsAfterTwoPasses(service));

    // The coordinator holds fewer: its index is not the one to copy
    documentCount = 0;
    warnings = warningsAfterTwoPasses(service);
    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0), warnings.get(0).endsWith("Documents being written make them differ for a moment"));
    assertTrue(warnings.get(0), warnings.get(0).contains("holds 1 documents, the coordinator's 0"));

    // A coordinator which does not answer in time, or on a former version
    documentCount = 999;
    doThrow(new RPCException("Replication timeout")).when(rpcService)
                                                    .executeCommandOnCoordinator(any(RemoteCommand.class), anyLong());
    assertEquals(List.of(), warningsAfterTwoPasses(service));

    // The coordinator has nothing to compare
    when(rpcService.isCoordinator()).thenReturn(true);
    assertEquals(List.of(), warningsAfterTwoPasses(service));
  }

  public void testTheCountsAreAskedByTheQueuesJobOutsideTheServicesLock() throws Exception {
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    documentCount = 999;
    JCRIndexingServiceImpl service = starting();
    // Whether each call for the count holds the lock a save waits for
    List<Boolean> calls = new ArrayList<>();
    doAnswer(invocation -> {
      calls.add(Thread.holdsLock(service));
      return Integer.valueOf(documentCount);
    }).when(rpcService)
      .executeCommandOnCoordinator(argThat(command -> command != null
                                                      && command.getId().startsWith(DocNumberRecoveryFilter.class.getName())),
                                   anyLong());
    SearchIndex index = searchIndex(service, refusingRecovery());
    service.replaceIndexBehindThePurge(index);
    index.init();
    try {
      // As a save does, on its own thread
      service.processIndexingQueue();
      assertEquals(List.of(), calls);
      service.consumeQueue();
      service.consumeQueue();
      assertEquals(List.of(false), calls);
    } finally {
      index.close();
    }
  }

  public void testNothingIsAskedOnceTheStopBegan() throws Exception {
    JCRIndexingServiceImpl service = starting();
    List<String> run = new ArrayList<>();
    // The stop begins while the queue's job runs the first one
    service.runAfterTheNextCompletePass(() -> {
      run.add("first");
      service.stop();
    });
    service.runAfterTheNextCompletePass(() -> run.add("second"));

    service.consumeQueue();
    service.consumeQueue();

    assertEquals(List.of("first"), run);
  }

  public void testATaskAddedDuringAPassWaitsForTheNextOne() throws Exception {
    JCRIndexingServiceImpl service = starting();
    List<String> run = new ArrayList<>();
    inRequest(() -> indexingQueueDAO.create(new JCRIndexQueueEntity("node",
                                                                    "repository_ws",
                                                                    JCRIndexingOperationType.DELETE,
                                                                    calendar(daysAgo(1)),
                                                                    false,
                                                                    OTHER_NODE)));
    // Added while the pass reads the queue, as by an index registered meanwhile
    AtomicBoolean added = new AtomicBoolean();
    doAnswer(invocation -> {
      if (!added.getAndSet(true)) {
        service.runAfterTheNextCompletePass(() -> run.add("added during"));
      }
      return null;
    }).when(searchManager).getChanges(any(), any());
    service.runAfterTheNextCompletePass(() -> run.add("added before"));

    service.consumeQueue();
    assertEquals(List.of("added before"), run);
    service.consumeQueue();
    assertEquals(List.of("added before", "added during"), run);
  }

  public void testAConfigurationKeepsTheRecoveryFiltersItNames() throws Exception {
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    documentCount = 999;
    JCRIndexingServiceImpl service = starting();
    SimpleParameterEntry named = new SimpleParameterEntry(QueryHandlerParams.PARAM_INDEX_RECOVERY_FILTER,
                                                          DocNumberRecoveryFilter.class.getName());

    // The named filter decides alone, as before: the counts differ
    assertEquals(0, documentsAfterOpening(searchIndex(service, refusingRecovery(), named), service));
    // Its count command is registered once: a second registration would take its
    // place, and its call would fail
    verify(rpcService, times(2)).registerCommand(any());

    // A configuration that cannot be read: the index is kept
    SearchIndex unread = searchIndex(service, refusingRecovery());
    when(unread.getContext().getContainer().getComponent(QueryHandlerEntry.class)).thenReturn(null);
    assertEquals(1, documentsAfterOpening(unread, service));
  }

  public void testTheCountWarningOffersNoCopyWhereNoneIsMade() throws Exception {
    server(OTHER_NODE, daysAgo(1), daysAgo(1), false);
    documentCount = 999;

    List<String> warnings = warningsAfterTwoPasses(starting(), SearchIndex.INDEX_RECOVERY_MODE_FROM_INDEXING);

    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0), warnings.get(0).endsWith("to index the repository again"));
  }

  /**
   * @return what the recovery filter warns about, from the start of an index of
   *         one document to the end of two passes over the queue
   */
  private List<String> warningsAfterTwoPasses(JCRIndexingServiceImpl service) throws Exception {
    return warningsAfterTwoPasses(service, SearchIndex.INDEX_RECOVERY_MODE_FROM_COORDINATOR);
  }

  private List<String> warningsAfterTwoPasses(JCRIndexingServiceImpl service, String recoveryMode) throws Exception {
    ListAppender<ILoggingEvent> log = new ListAppender<>();
    log.start();
    Logger logger = (Logger) LoggerFactory.getLogger(KeptIndexRecoveryFilter.class);
    logger.addAppender(log);
    SearchIndex index = searchIndex(service, refusingRecovery());
    index.setIndexRecoveryMode(recoveryMode);
    service.replaceIndexBehindThePurge(index);
    index.init();
    try {
      // Nothing is compared at the start
      assertEquals(List.of(), log.list);
      service.consumeQueue();
      service.consumeQueue();
    } finally {
      index.close();
      logger.detachAppender(log);
    }
    return log.list.stream()
                   .filter(event -> event.getLevel() == Level.WARN)
                   .map(ILoggingEvent::getFormattedMessage)
                   .toList();
  }

  private long markedByThisNode() {
    return inRequest(() -> indexingQueueDAO.findAll()
                                           .stream()
                                           .filter(operation -> operation.getNodes().contains(THIS_NODE))
                                           .count());
  }

  /**
   * @return a started service of this node, which is not the coordinator
   */
  private JCRIndexingServiceImpl starting() throws Exception {
    when(rpcService.isCoordinator()).thenReturn(false);
    return service(params());
  }

  /**
   * @return a started service of this node, whose coordinator's status file
   *         names the operation: the service marks those before it
   */
  private JCRIndexingServiceImpl startingBesideACoordinatorAt(long lastOperationId) throws Exception {
    when(rpcService.isCoordinator()).thenReturn(false);
    File system = new File(indexes, "system");
    QueryHandler handler = handler(system);
    byte[] status = (lastOperationId + ";" + OTHER_NODE).getBytes();
    when(handler.getContext()
                .getIndexRecovery()
                .getIndexFile("../" + JCRIndexingServiceImpl.LAST_OPERATION_FILE_NAME)).thenReturn(new ByteArrayInputStream(status));
    SimpleParameterEntry indexDirectory = new SimpleParameterEntry(QueryHandlerParams.PARAM_INDEX_DIR, system.getAbsolutePath());
    return service(params(), handler, new QueryHandlerEntry(SearchIndex.class.getName(), new ArrayList<>(List.of(indexDirectory))));
  }

  private JCRIndexingServiceImpl service(InitParams params) throws Exception {
    return service(params, handler(new File(indexes, "system")), mock(QueryHandlerEntry.class));
  }

  private JCRIndexingServiceImpl service(InitParams params, QueryHandler handler, QueryHandlerEntry config) throws Exception {
    JCRIndexingServiceImpl indexingService = new JCRIndexingServiceImpl(null,
                                                                        entityManagerService,
                                                                        repositoryOfTheIndexes(),
                                                                        dao,
                                                                        params) {
      @Override
      long currentTimeMillis() {
        return clock == null ? super.currentTimeMillis() : clock;
      }

      @Override
      long nanoTime() {
        nanos += nanoStep;
        return nanos;
      }

      @Override
      int purgeBatchSize() {
        return batchSize;
      }
    };
    indexingService.init(handler, config);
    return indexingService;
  }

  /**
   * @return a repository whose system index is in the folder of the indexes, so
   *         that the node's status file is beside it
   */
  private RepositoryService repositoryOfTheIndexes() throws Exception {
    RepositoryEntry configuration = mock(RepositoryEntry.class);
    when(configuration.getSystemWorkspaceName()).thenReturn("system");
    QueryHandlerEntry queryHandler = mock(QueryHandlerEntry.class);
    when(queryHandler.getParameterValue(QueryHandlerParams.PARAM_INDEX_DIR)).thenReturn(new File(indexes,
                                                                                                "system").getAbsolutePath());
    WorkspaceEntry workspace = mock(WorkspaceEntry.class);
    when(workspace.getQueryHandler()).thenReturn(queryHandler);
    WorkspaceContainerFacade workspaceContainer = mock(WorkspaceContainerFacade.class);
    when(workspaceContainer.getComponent(WorkspaceEntry.class)).thenReturn(workspace);
    ManageableRepository repository = mock(ManageableRepository.class);
    when(repository.getConfiguration()).thenReturn(configuration);
    when(repository.getWorkspaceContainer("system")).thenReturn(workspaceContainer);
    WorkspaceContainerFacade content = mock(WorkspaceContainerFacade.class);
    when(content.getComponent(SearchManager.class)).thenReturn(searchManager);
    when(repository.getWorkspaceContainer("ws")).thenReturn(content);
    RepositoryServiceConfiguration repositories = mock(RepositoryServiceConfiguration.class);
    when(repositories.getDefaultRepositoryName()).thenReturn("repository");
    RepositoryService repositoryService = mock(RepositoryService.class);
    when(repositoryService.getCurrentRepository()).thenReturn(repository);
    when(repositoryService.getConfig()).thenReturn(repositories);
    return repositoryService;
  }

  /**
   * @return the handler of an index that the start can replace by another
   *         server's, when this node is not the coordinator
   */
  private QueryHandler handler(File index) {
    QueryHandlerContext context = mock(QueryHandlerContext.class);
    when(context.getRPCService()).thenReturn(rpcService);
    when(context.getIndexDirectory()).thenReturn(index.getAbsolutePath());
    when(context.isRecoveryFilterUsed()).thenReturn(true);
    IndexRecovery indexRecovery = mock(IndexRecovery.class);
    try {
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(true);
      byte[] copy = copyOfAnIndex();
      when(indexRecovery.getIndexFolderInZip()).thenAnswer(invocation -> new ByteArrayInputStream(copy));
    } catch (RepositoryException | IOException e) {
      throw new IllegalStateException(e);
    }
    when(context.getIndexRecovery()).thenReturn(indexRecovery);
    when(context.isEnableRemoteCalls()).thenReturn(true);
    QueryHandler handler = mock(QueryHandler.class);
    when(handler.getContext()).thenReturn(context);
    return handler;
  }

  private QueryHandler copying(File index) throws RPCException {
    when(rpcService.isCoordinator()).thenReturn(false);
    // The coordinator, whose index lacks nothing unless the test says otherwise
    if (!servers().containsKey(coordinator)) {
      server(coordinator, daysAgo(1), daysAgo(1), false);
    }
    return handler(index);
  }

  /**
   * @return a recovery that finds no other index ready to be copied
   */
  private static IndexRecovery refusingRecovery() throws RepositoryException {
    IndexRecovery indexRecovery = mock(IndexRecovery.class);
    when(indexRecovery.checkIndexReady(anyLong())).thenReturn(false);
    return indexRecovery;
  }

  /**
   * @return a search index over a folder which holds one document, as a cluster
   *         node opens it
   */
  private SearchIndex searchIndex(JCRIndexingServiceImpl service,
                                  IndexRecovery indexRecovery,
                                  SimpleParameterEntry... parameters) throws Exception {
    File directory = luceneIndex();
    QueryHandlerEntry config = new QueryHandlerEntry(SearchIndex.class.getName(), new ArrayList<>(List.of(parameters)));
    SearchIndex index = new SearchIndex(config, null);
    WorkspaceContainerFacade workspace = mock(WorkspaceContainerFacade.class);
    when(workspace.getComponent(QueryHandlerEntry.class)).thenReturn(config);
    when(workspace.getComponent(JCRIndexingService.class)).thenReturn(service);
    QueryHandlerContext context = mock(QueryHandlerContext.class);
    when(context.getContainer()).thenReturn(workspace);
    when(context.getIndexDirectory()).thenReturn(directory.getAbsolutePath());
    when(context.getRPCService()).thenReturn(rpcService);
    when(context.getIndexRecovery()).thenReturn(indexRecovery);
    when(context.isRecoveryFilterUsed()).thenReturn(true);
    when(context.isCreateInitialIndex()).thenReturn(true);
    when(context.getRepositoryName()).thenReturn("repository");
    when(context.getItemStateManager()).thenReturn(mock(ItemDataConsumer.class));
    when(context.getNamespaceRegistry()).thenReturn(mock(NamespaceRegistryImpl.class));
    when(context.getExtractor()).thenReturn(mock(DocumentReaderService.class));
    NodeData root = mock(NodeData.class);
    when(root.getIdentifier()).thenReturn("root");
    IndexingTree indexingTree = mock(IndexingTree.class);
    when(indexingTree.getIndexingRoot()).thenReturn(root);
    when(context.getIndexingTree()).thenReturn(indexingTree);
    index.setContext(context);
    index.setIndexerIoModeHandler(new IndexerIoModeHandler(IndexerIoMode.READ_WRITE));
    return index;
  }

  /**
   * Opens the index as a node's start does
   */
  private int documentsAfterOpening(SearchIndex index, JCRIndexingServiceImpl service) throws Exception {
    service.replaceIndexBehindThePurge(index);
    index.init();
    try {
      return documents(index);
    } finally {
      index.close();
    }
  }

  private static int documents(SearchIndex index) throws Exception {
    Method count = MultiIndex.class.getDeclaredMethod("numDocs");
    count.setAccessible(true);
    return (int) count.invoke(index.getIndex());
  }

  /**
   * @return the folder of a search index of one document, as the engine lays it
   */
  private File luceneIndex() throws IOException {
    File directory = Files.createTempDirectory(indexes.toPath(), "lucene").toFile();
    try (Directory folder = FSDirectory.open(directory)) {
      IndexInfos names = new IndexInfos();
      names.setDirectory(folder);
      names.addName("_0");
      names.write();
    }
    try (Directory segments = FSDirectory.open(new File(directory, "_0"));
        IndexWriter writer = new IndexWriter(segments, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer()))) {
      Document document = new Document();
      document.add(new Field(FieldNames.UUID, "node", Field.Store.YES, Field.Index.NOT_ANALYZED_NO_NORMS));
      document.add(new Field(FieldNames.PARENT, "", Field.Store.YES, Field.Index.NOT_ANALYZED_NO_NORMS));
      writer.addDocument(document);
    }
    return directory;
  }

  private static long lostWrites(ListAppender<ILoggingEvent> log) {
    return log.list.stream()
                   .filter(event -> event.getLevel() == Level.WARN)
                   .filter(event -> event.getFormattedMessage().startsWith("Could not write this server's entry"))
                   .count();
  }

  /**
   * @return the archive of another server's index, which lists "copy"
   */
  private static byte[] copyOfAnIndex() throws IOException {
    return archive(List.of("copy"), List.of("copy"), List.of());
  }

  /**
   * @return the archive of an index folder whose list names {@code listed}, no
   *         list when null, holding an index in each folder of {@code indexed}
   *         and nothing in each of {@code empty}
   */
  private static byte[] archive(List<String> listed, List<String> indexed, List<String> empty) throws IOException {
    File folder = Files.createTempDirectory("copy").toFile();
    File zip = File.createTempFile("copy", ".zip");
    try {
      if (listed != null) {
        try (Directory directory = FSDirectory.open(folder)) {
          IndexInfos names = new IndexInfos();
          names.setDirectory(directory);
          listed.forEach(names::addName);
          names.write();
        }
      }
      for (String name : indexed) {
        try (Directory directory = FSDirectory.open(new File(folder, name))) {
          new IndexWriter(directory, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())).close();
        }
      }
      for (String name : empty) {
        Files.createDirectory(new File(folder, name).toPath());
      }
      DirectoryHelper.compressDirectory(folder, zip, "indexes");
      return Files.readAllBytes(zip.toPath());
    } finally {
      Files.delete(zip.toPath());
      DirectoryHelper.removeDirectory(folder);
    }
  }

  private static int secondEntry(byte[] archive) {
    for (int i = 1; i < archive.length - 3; i++) {
      if (archive[i] == 'P' && archive[i + 1] == 'K' && archive[i + 2] == 3 && archive[i + 3] == 4) {
        return i;
      }
    }
    throw new IllegalStateException("The archive holds one entry");
  }

  /**
   * @return what the index lists: "own" as made here, "copy" as copied
   */
  private static String list(File index) throws IOException {
    String content = Files.readString(new File(index, "indexes").toPath(), StandardCharsets.ISO_8859_1);
    // An index made here holds the word itself, a copy a real list of its names
    if ("own".equals(content) || "copy".equals(content)) {
      return content;
    }
    IndexInfos names = new IndexInfos();
    try (Directory directory = FSDirectory.open(index)) {
      names.setDirectory(directory);
      names.read();
    }
    return String.join(",", names.getNames());
  }

  private static ListAppender<ILoggingEvent> log() {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    ((Logger) LoggerFactory.getLogger(JCRIndexingServiceImpl.class)).addAppender(appender);
    return appender;
  }

  private static String errors(ListAppender<ILoggingEvent> log) {
    return log.list.stream()
                   .filter(event -> event.getLevel() == Level.ERROR)
                   .map(ILoggingEvent::getFormattedMessage)
                   .collect(Collectors.joining("\n"));
  }

  private static InitParams paramsOf(String node) {
    InitParams params = new InitParams();
    params.addParameter(valueParam("cluster.node.name", node));
    return params;
  }

  private static InitParams params(String... nameAndValue) {
    InitParams params = new InitParams();
    params.addParameter(valueParam("cluster.node.name", THIS_NODE));
    if (nameAndValue.length == 2) {
      params.addParameter(valueParam(nameAndValue[0], nameAndValue[1]));
    }
    return params;
  }

  private static ValueParam valueParam(String name, String value) {
    ValueParam param = new ValueParam();
    param.setName(name);
    param.setValue(value);
    return param;
  }

  private static long daysAgo(int days) {
    return System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days);
  }

  private static Calendar calendar(long millis) {
    Calendar calendar = Calendar.getInstance();
    calendar.setTimeInMillis(millis);
    return calendar;
  }

  private void lastOperation(long id, String node) throws IOException {
    Files.writeString(new File(indexes, JCRIndexingServiceImpl.LAST_OPERATION_FILE_NAME).toPath(), id + ";" + node);
  }

  /**
   * @return an index's folder, holding a list of its segments
   */
  private File index(String name) throws IOException {
    File index = Files.createTempDirectory(indexes.toPath(), name).toFile();
    Files.writeString(new File(index, "indexes").toPath(), "own");
    return index;
  }

  private <T> T inRequest(Supplier<T> call) {
    RequestLifeCycle.begin(entityManagerService);
    try {
      return call.get();
    } finally {
      RequestLifeCycle.end();
    }
  }

  private JCRIndexQueueEntity operation(long queuedAt, String producer, String... appliedBy) {
    JCRIndexQueueEntity operation = new JCRIndexQueueEntity(UUID.randomUUID().toString(),
                                                            "ws",
                                                            JCRIndexingOperationType.CREATE,
                                                            calendar(queuedAt),
                                                            false,
                                                            producer);
    for (String node : appliedBy) {
      operation.addNode(node);
    }
    return inRequest(() -> indexingQueueDAO.create(operation));
  }

  private Set<Long> remaining() {
    return inRequest(() -> indexingQueueDAO.findAll().stream().map(JCRIndexQueueEntity::getId).collect(Collectors.toSet()));
  }

  private void server(String name, Long lastPass, long seen, boolean dropped) {
    server(name, lastPass, seen, dropped, null, null);
  }

  private void server(String name, Long lastPass, long seen, boolean dropped, Long applied, Long missingUpTo) {
    inRequest(() -> {
      indexingQueueDAO.saveServer(name, new JCRIndexingServer(lastPass, seen, dropped, applied, missingUpTo));
      return null;
    });
  }

  private Map<String, JCRIndexingServer> servers() {
    return inRequest(() -> indexingQueueDAO.findServers());
  }

  private void purged(long upToId) {
    inRequest(() -> {
      // Creates the row, as a purge's batch does before it raises it
      indexingQueueDAO.lockPurge();
      indexingQueueDAO.raisePurgedUpTo(upToId, calendar(daysAgo(8)));
      return null;
    });
  }

  private JCRIndexPurgeEntity purge() {
    return inRequest(() -> indexingQueueDAO.findPurge());
  }

  private void emptyTheQueue() {
    RequestLifeCycle.begin(entityManagerService);
    try {
      indexingQueueDAO.deleteAll();
      indexingQueueDAO.findServers().keySet().forEach(indexingQueueDAO::removeServer);
      EntityManager entityManager = entityManagerService.getEntityManager();
      entityManager.getTransaction().begin();
      entityManager.createQuery("UPDATE JCRIndexingPurge purge SET purge.purgedUpToId = 0, purge.purgedUpTo = NULL")
                   .executeUpdate();
      entityManager.getTransaction().commit();
    } finally {
      RequestLifeCycle.end();
    }
  }
}
