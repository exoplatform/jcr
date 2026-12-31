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
package org.exoplatform.services.jcr.impl.core.query;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.jcr.RepositoryException;

import junit.framework.TestCase;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Version;
import org.exoplatform.services.jcr.impl.core.query.lucene.MultiIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.mockito.stubbing.Answer;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.exoplatform.services.rpc.jgv3.RPCServiceImpl;

/**
 * The copy of an index another node asks for is made of the index's files: the
 * changes still in the volatile index are written to them first.
 */
public class TestIndexRecoveryCopy extends TestCase
{
   private File indexDirectory;

   @Override
   protected void setUp() throws Exception
   {
      super.setUp();
      indexDirectory = Files.createTempDirectory("index-to-copy").toFile();
      Files.writeString(new File(indexDirectory, "indexes").toPath(), "segments");
   }

   @Override
   protected void tearDown() throws Exception
   {
      DirectoryHelper.removeDirectory(indexDirectory);
      super.tearDown();
   }

   public void testTheCopyIsPreparedAfterTheVolatileIndexIsFlushed() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      RemoteCommand prepare = prepareIndexesForCopy(searchManager(index, IndexerIoMode.READ_WRITE));

      Serializable zipName = prepare.execute(new Serializable[0]);

      verify(index).flush();
      File zip = new File(System.getProperty("java.io.tmpdir"), (String)zipName);
      assertTrue(zip.exists());
      Files.delete(zip.toPath());
   }

   public void testAReadOnlyIndexIsCopiedWithoutAFlush() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      RemoteCommand prepare = prepareIndexesForCopy(searchManager(index, IndexerIoMode.READ_ONLY));

      Serializable zipName = prepare.execute(new Serializable[0]);

      verify(index, never()).flush();
      Files.delete(new File(System.getProperty("java.io.tmpdir"), (String)zipName).toPath());
   }

   public void testTheCopyIsRefusedWhenTheVolatileIndexCannotBeFlushed() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      doThrow(new IOException("disk full")).when(index).flush();
      RemoteCommand prepare = prepareIndexesForCopy(searchManager(index, IndexerIoMode.READ_WRITE));

      try
      {
         prepare.execute(new Serializable[0]);
         fail("A copy that lacks the volatile index must be refused");
      }
      catch (IOException e)
      {
         assertEquals("disk full", e.getMessage());
      }
   }

   public void testTheIndexIsBeingPreparedForACopyFromTheFlushToTheZip() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      List<IndexRecoveryImpl> recovery = new ArrayList<>();
      List<Boolean> preparingAtTheFlush = new ArrayList<>();
      doAnswer(invocation -> preparingAtTheFlush.add(recovery.get(0).isPreparingACopy())).when(index).flush();
      RemoteCommand prepare = prepareIndexesForCopy(searchManager(index, IndexerIoMode.READ_WRITE), recovery);

      Serializable zipName = prepare.execute(new Serializable[0]);

      assertEquals(List.of(true), preparingAtTheFlush);
      assertFalse(recovery.get(0).isPreparingACopy());
      Files.delete(new File(System.getProperty("java.io.tmpdir"), (String)zipName).toPath());
   }

   public void testARefusedCopyIsNoLongerBeingPrepared() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      doThrow(new IOException("disk full")).when(index).flush();
      List<IndexRecoveryImpl> recovery = new ArrayList<>();
      RemoteCommand prepare = prepareIndexesForCopy(searchManager(index, IndexerIoMode.READ_WRITE), recovery);

      try
      {
         prepare.execute(new Serializable[0]);
         fail("A copy that lacks the volatile index must be refused");
      }
      catch (IOException e)
      {
         assertFalse(recovery.get(0).isPreparingACopy());
      }
   }

   public void testACopyIsReadToItsEnd() throws Exception
   {
      List<String> commands = new ArrayList<>();
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(commands, new byte[]{1, 2, 3}, new byte[]{4}));

      List<Byte> received = new ArrayList<>();
      try (InputStream copy = recovery.getIndexFolderInZip())
      {
         byte[] buffer = new byte[2];
         for (int length = copy.read(buffer); length > 0; length = copy.read(buffer))
         {
            for (int i = 0; i < length; i++)
            {
               received.add(buffer[i]);
            }
         }
      }

      assertEquals(Arrays.asList((byte)1, (byte)2, (byte)3, (byte)4), received);
      assertEquals("The coordinator deletes the copy", "cleanupIndexesAfterCopy", commands.get(commands.size() - 1));
   }

   public void testACopyThatTheNewCoordinatorDoesNotHoldIsRefused() throws Exception
   {
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(new ArrayList<>(), new byte[0]));

      try
      {
         recovery.getIndexFolderInZip();
         fail("An empty copy must be refused");
      }
      catch (RepositoryException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("copy.zip"));
      }
   }

   public void testACopyThatLosesItsCoordinatorIsRefused() throws Exception
   {
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(new ArrayList<>(), new byte[]{1, 2, 3}, new byte[0]));

      InputStream copy = recovery.getIndexFolderInZip();
      assertEquals(3, copy.read(new byte[10]));
      try
      {
         copy.read(new byte[10]);
         fail("A truncated copy must be refused");
      }
      catch (IOException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("copy.zip"));
      }
   }

   public void testANodeThatBecomesTheCoordinatorDoesNotCopyItsOwnIndex() throws Exception
   {
      List<String> commands = new ArrayList<>();
      RPCService rpcService = coordinator(commands, new byte[]{1, 2, 3});
      when(rpcService.isCoordinator()).thenReturn(true);
      IndexRecoveryImpl recovery = recoveryFrom(rpcService);

      try
      {
         recovery.getIndexFolderInZip();
         fail("The copy of the node's own index must be refused");
      }
      catch (RepositoryException e)
      {
         assertEquals(Arrays.asList("prepareIndexesForCopy", "cleanupIndexesAfterCopy"), commands);
      }
   }

   public void testACopyIsRefusedWhileTheFirstIndexIsBeingBuilt() throws Throwable
   {
      MultiIndex index = mock(MultiIndex.class);
      Map<String, RemoteCommand> commands = commands(searchManager(index, new AtomicBoolean(false)));

      assertRefused(commands.get("prepareIndexesForCopy"));
      verify(index, never()).flush();
   }

   public void testACopyIsAcceptedOnceTheFirstIndexIsFinished() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(false);
      Map<String, RemoteCommand> commands = commands(searchManager(mock(MultiIndex.class), online));

      online.set(true);

      assertAccepted(commands.get("prepareIndexesForCopy"));
   }

   public void testACopyIsAcceptedWhenARemoteCallPutTheIndexOffline() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      Map<String, RemoteCommand> commands = commands(searchManager(mock(MultiIndex.class), online));

      commands.get("changeIndexMode").execute(new Serializable[]{false});

      assertFalse(online.get());
      assertAccepted(commands.get("prepareIndexesForCopy"));
   }

   public void testTheIndexStaysOffUntilTheCopyThatSwitchedItOffEnds() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      Map<String, RemoteCommand> commands = new HashMap<>();
      recoveryRegistering(mock(RPCService.class), searchManager(mock(MultiIndex.class), online), commands);
      IndexRecoveryImpl first = recoveryOfANodeAskingThe(commands);
      IndexRecoveryImpl second = recoveryOfANodeAskingThe(commands);

      first.setIndexOffline();
      try
      {
         second.setIndexOffline();
         fail("A second copy must be refused");
      }
      catch (RepositoryException e)
      {
         assertTrue(e.getCause().getCause().getMessage().contains("already switched off"));
      }

      // As the rsync strategy does after a refusal
      second.setIndexOnline();
      assertFalse(online.get());

      first.setIndexOnline();
      assertTrue(online.get());

      // The end of a copy that arrives twice leaves the next copy alone
      second.setIndexOffline();
      first.setIndexOnline();
      assertFalse(online.get());
      second.setIndexOnline();
      assertTrue(online.get());
   }

   public void testASwitchOffIsRefusedWhileTheIndexIsBeingBuilt() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(false);
      Map<String, RemoteCommand> commands = commands(searchManager(mock(MultiIndex.class), online));

      assertRefused(commands.get("changeIndexMode"), false);

      assertRefused(commands.get("prepareIndexesForCopy"));
      commands.get("changeIndexMode").execute(new Serializable[]{true});
      assertFalse(online.get());
   }

   public void testASwitchOffThatFailsIsNotRecorded() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      SearchManager searchManager = searchManager(mock(MultiIndex.class), online);
      doThrow(new IOException("disk full")).when(searchManager).setOnline(eq(false), eq(false), eq(false));
      Map<String, RemoteCommand> commands = commands(searchManager);

      try
      {
         commands.get("changeIndexMode").execute(new Serializable[]{false});
         fail("The failure of the switch must reach the node that asked for it");
      }
      catch (IOException e)
      {
         assertEquals("disk full", e.getMessage());
      }

      // The index is then built again
      online.set(false);
      assertRefused(commands.get("prepareIndexesForCopy"));
      commands.get("changeIndexMode").execute(new Serializable[]{true});
      assertFalse(online.get());
   }

   public void testANodeWhoseSwitchOffFailsHasNothingToSwitchOn() throws Throwable
   {
      RPCService rpcService = mock(RPCService.class);
      Map<String, RemoteCommand> commands = new HashMap<>();
      IndexRecoveryImpl recovery =
         recoveryRegistering(rpcService, searchManager(mock(MultiIndex.class), new AtomicBoolean(true)), commands);

      // Refused by the coordinator, then failed in any other way
      for (Exception failure : Arrays.asList(new RPCException("refused"), new IllegalArgumentException("failed")))
      {
         doThrow(failure).when(rpcService).executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class));
         try
         {
            recovery.setIndexOffline();
            fail("The failure of the switch must be told");
         }
         catch (Exception e)
         {
            assertEquals(Boolean.FALSE,
                         commands.get("requestForResponsibleToSetIndexOnline").execute(new Serializable[0]));
         }
      }
   }

   public void testACopyIsRefusedWhenTheIndexIsBuiltAgainAfterARemoteCall() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      Map<String, RemoteCommand> commands = commands(searchManager(mock(MultiIndex.class), online));
      commands.get("changeIndexMode").execute(new Serializable[]{false});
      commands.get("changeIndexMode").execute(new Serializable[]{true});
      assertTrue(online.get());

      online.set(false);

      assertRefused(commands.get("prepareIndexesForCopy"));
   }

   public void testASwitchOnLeavesAnIndexBeingBuiltOffline() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(false);
      Map<String, RemoteCommand> commands = commands(searchManager(mock(MultiIndex.class), online));

      // The node that asked for a copy ends it on a coordinator it never switched off
      commands.get("changeIndexMode").execute(new Serializable[]{true});

      assertFalse(online.get());
      assertRefused(commands.get("prepareIndexesForCopy"));
   }

   public void testATopologyChangeLeavesAnIndexBeingBuiltOffline() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(false);
      SearchManager searchManager = searchManager(mock(MultiIndex.class), online);
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.isCoordinator()).thenReturn(true);
      Map<String, RemoteCommand> commands = new HashMap<>();
      IndexRecoveryImpl recovery = recoveryRegistering(rpcService, searchManager, commands);
      assertRefused(commands.get("changeIndexMode"), false);

      recovery.onChange(null);

      verify(searchManager, after(500).never()).setOnline(eq(true), anyBoolean(), anyBoolean());
      assertFalse(online.get());
   }

   public void testAnIndexSwitchedOffByACallIsSwitchedOnOnceItsAskerHasLeft() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.isCoordinator()).thenReturn(true);
      Map<String, RemoteCommand> commands = new HashMap<>();
      IndexRecoveryImpl recovery =
         recoveryRegistering(rpcService, searchManager(mock(MultiIndex.class), online), commands);
      commands.get("changeIndexMode").execute(new Serializable[]{false});

      // No node says it is the one that has to switch the index on
      recovery.onChange(null);

      // The switch is made by a thread of its own
      long end = System.currentTimeMillis() + 5000;
      while (!recovery.isOnline && System.currentTimeMillis() < end)
      {
         Thread.sleep(10);
      }
      assertTrue(online.get());
      online.set(false);
      assertRefused(commands.get("prepareIndexesForCopy"));
   }

   public void testASwitchOffThatArrivesDuringASwitchOnIsNotLost() throws Throwable
   {
      AtomicBoolean online = new AtomicBoolean(true);
      CountDownLatch switching = new CountDownLatch(1);
      CountDownLatch switched = new CountDownLatch(1);
      SearchManager searchManager = searchManager(mock(MultiIndex.class), online);
      doAnswer(invocation -> {
         switching.countDown();
         switched.await(5, TimeUnit.SECONDS);
         online.set(true);
         return null;
      }).when(searchManager).setOnline(eq(true), eq(false), eq(false));
      RemoteCommand changeIndexMode = commands(searchManager).get("changeIndexMode");
      changeIndexMode.execute(new Serializable[]{false});

      // A node ends its copy, another one starts its own while the index is switched on
      Thread first = executing(changeIndexMode, true);
      assertTrue(switching.await(5, TimeUnit.SECONDS));
      Thread second = executing(changeIndexMode, false);
      second.join(500);
      switched.countDown();
      first.join(5000);
      second.join(5000);

      assertFalse(online.get());
   }

   public void testEachQuestionToTheCoordinatorHasItsLimit() throws Exception
   {
      Map<String, Object> limits = new HashMap<>();
      IndexRecoveryImpl recovery =
         recoveryFrom(coordinator(mock(RPCServiceImpl.class), new ArrayList<>(), limits, new byte[]{1}));

      recovery.checkIndexReady(30000);
      try (InputStream copy = recovery.getIndexFolderInZip())
      {
         while (copy.read(new byte[10]) > 0)
         {
         }
      }

      assertEquals(30000L, limits.get("checkIndexIsReady"));
      // asked to tell which coordinator the copy waits for
      assertEquals(30000L, limits.get("getCoordinatorAddress"));
      // The coordinator packs its whole index in this call
      assertEquals(Boolean.TRUE, limits.get("prepareIndexesForCopy"));
      assertEquals(60000L, limits.get("getAllIndexes"));
      assertEquals(30000L, limits.get("cleanupIndexesAfterCopy"));
   }

   /**
    * The rsync strategy has no second try: its questions wait as long as a
    * synchronous call does, a limit would have the index built where it waited.
    */
   public void testTheQuestionsOfTheRsyncStrategyHaveNoLimitOfTheirOwn() throws Exception
   {
      Map<String, Object> limits = new HashMap<>();
      IndexRecoveryImpl recovery =
         recoveryFrom(coordinator(mock(RPCServiceImpl.class), new ArrayList<>(), limits));

      assertTrue(recovery.checkIndexReady());
      assertEquals("10.0.0.1", recovery.getCoordinatorAddress());

      assertEquals(Boolean.TRUE, limits.get("checkIndexIsReady"));
      assertEquals(Boolean.TRUE, limits.get("getCoordinatorAddress"));
   }

   public void testAPieceOfAFileHasItsLimit() throws Exception
   {
      Map<String, Object> limits = new HashMap<>();
      IndexRecoveryImpl recovery =
         recoveryFrom(coordinator(mock(RPCService.class), new ArrayList<>(), limits, new byte[]{1}));

      recovery.getIndexFile("_0/segments");

      assertEquals(60000L, limits.get("getIndexFile"));
      // A file of the index is not a copy the coordinator made for this node
      assertFalse(limits.containsKey("cleanupIndexesAfterCopy"));
   }

   public void testACopyThatCannotBePackedLeavesNoFile() throws Throwable
   {
      // an empty folder can't be packed
      for (File file : indexDirectory.listFiles())
      {
         DirectoryHelper.removeDirectory(file);
      }
      Set<String> before = copies();

      try
      {
         prepareIndexesForCopy(searchManager(mock(MultiIndex.class), IndexerIoMode.READ_WRITE))
            .execute(new Serializable[0]);
         fail("The packing must fail");
      }
      catch (IOException e)
      {
         Set<String> left = copies();
         left.removeAll(before);
         assertEquals(Collections.emptySet(), left);
      }
   }

   /**
    * A flush of the coordinator adds an index while the copy is packed: the list
    * in the copy names no index the copy lacks, and the node that asked accepts it.
    */
   public void testAnIndexAddedWhileTheCopyIsPackedIsNotNamedInIt() throws Throwable
   {
      writeList("_0");
      try (Directory index = FSDirectory.open(new File(indexDirectory, "_0")))
      {
         new IndexWriter(index, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())).close();
      }
      SearchManager searchManager = searchManager(mock(MultiIndex.class), IndexerIoMode.READ_WRITE);
      // the flush comes right after the folder is listed
      when(searchManager.getIndexDirectory()).thenReturn(new File(indexDirectory.getPath())
      {
         @Override
         public String[] list()
         {
            String[] names = super.list();
            new File(indexDirectory, "_1").mkdir();
            writeList("_0", "_1");
            return names;
         }
      });

      String zipName = (String)prepareIndexesForCopy(searchManager).execute(new Serializable[0]);

      File zip = new File(System.getProperty("java.io.tmpdir"), zipName);
      File received = Files.createTempDirectory("received").toFile();
      try (InputStream copied = new FileInputStream(zip))
      {
         IndexRecovery asked = mock(IndexRecovery.class);
         when(asked.checkIndexReady(anyLong())).thenReturn(true);
         when(asked.getIndexFolderInZip()).thenReturn(copied);
         IndexCopyFromCoordinator copy =
            new IndexCopyFromCoordinator(asked, mock(RPCService.class), false, received, "indexes");
         copy.retryPause = 10;

         assertTrue(copy.copy());

         assertTrue(new File(received, "_0").isDirectory());
         assertFalse(new File(received, "_1").exists());
         assertTrue(Arrays.equals(list("_0"), Files.readAllBytes(new File(received, "indexes").toPath())));
      }
      finally
      {
         DirectoryHelper.removeDirectory(received);
         Files.delete(zip.toPath());
      }
   }

   public void testAPieceThatDoesNotComeIsAskedAgain() throws Exception
   {
      RPCService rpcService = coordinator(new ArrayList<>(), new byte[0]);
      AtomicInteger asked = new AtomicInteger();
      when(rpcService.executeCommandOnCoordinator(any(), anyLong(), any(Serializable[].class))).thenAnswer(invocation -> {
         if (asked.incrementAndGet() < 3)
         {
            throw new RPCException("No answer");
         }
         return asked.get() == 3 ? new byte[]{1, 2} : null;
      });

      try (InputStream copy = recoveryFrom(rpcService).getIndexFolderInZip())
      {
         assertEquals(2, copy.read(new byte[10]));
      }
   }

   public void testAPieceThatNeverComesFailsTheCopyAfterThreeTimes() throws Exception
   {
      RPCService rpcService = coordinator(new ArrayList<>());
      AtomicInteger pieces = new AtomicInteger();
      when(rpcService.executeCommandOnCoordinator(any(), anyLong(), any(Serializable[].class))).thenAnswer(invocation -> {
         if (((RemoteCommand)invocation.getArgument(0)).getId().contains("-getAllIndexes-"))
         {
            pieces.incrementAndGet();
            throw new RPCException("No answer");
         }
         return true;
      });

      try
      {
         recoveryFrom(rpcService).getIndexFolderInZip();
         fail("The copy must fail");
      }
      catch (RepositoryException e)
      {
         assertEquals(3, pieces.get());
      }
   }

   private void writeList(String... names)
   {
      try
      {
         Files.write(new File(indexDirectory, "indexes").toPath(), list(names));
      }
      catch (IOException e)
      {
         throw new UncheckedIOException(e);
      }
   }

   /**
    * The file which lists the indexes of an index folder.
    */
   private static byte[] list(String... names) throws IOException
   {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (DataOutputStream out = new DataOutputStream(bytes))
      {
         // the counter of the next index name, then the names
         out.writeInt(10);
         out.writeInt(names.length);
         for (String name : names)
         {
            out.writeUTF(name);
         }
      }
      return bytes.toByteArray();
   }

   private static Set<String> copies()
   {
      String[] names = new File(System.getProperty("java.io.tmpdir"))
         .list((folder, name) -> name.startsWith("jcr") && name.endsWith("indexes"));
      return new HashSet<>(Arrays.asList(names));
   }

   public void testTheWaitForThePreparationOfACopyIsTold() throws Exception
   {
      CountDownLatch told = new CountDownLatch(1);
      AtomicInteger tellings = new AtomicInteger();
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class))).thenAnswer(invocation -> {
         assertTrue("The wait must be told", told.await(10, TimeUnit.SECONDS));
         return "copy.zip";
      });
      IndexRecoveryImpl recovery =
         new IndexRecoveryImpl(rpcService, searchManager(mock(MultiIndex.class), IndexerIoMode.READ_WRITE))
         {
            @Override
            void stillPreparing(String coordinator, long elapsed)
            {
               super.stillPreparing(coordinator, elapsed);
               tellings.incrementAndGet();
               told.countDown();
            }
         };
      recovery.preparationNoticePeriod = 10;

      try
      {
         // the coordinator then gives no piece
         recovery.getIndexFolderInZip();
         fail("A copy that gives nothing must be refused");
      }
      catch (RepositoryException e)
      {
         // a telling that was running as the answer came has ended
         Thread.sleep(50);
         int told10 = tellings.get();
         Thread.sleep(200);
         assertEquals("Nothing is told once the coordinator has answered", told10, tellings.get());
      }
   }

   public void testACopyWhoseFirstPieceIsNullIsRefused() throws Exception
   {
      List<String> commands = new ArrayList<>();
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(commands));

      try
      {
         recovery.getIndexFolderInZip();
         fail("A copy that gives nothing must be refused");
      }
      catch (RepositoryException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("copy.zip"));
         assertEquals("The coordinator deletes the copy no stream will close",
                      "cleanupIndexesAfterCopy", commands.get(commands.size() - 1));
      }
   }

   public void testACoordinatorThatGivesNoAnswerIsNotReady() throws Exception
   {
      IndexRecoveryImpl recovery = recoveryFrom(mock(RPCService.class));

      assertFalse(recovery.checkIndexReady());
   }

   private static Thread executing(RemoteCommand command, Serializable argument)
   {
      Thread thread = new Thread(() -> {
         try
         {
            command.execute(new Serializable[]{argument});
         }
         catch (Throwable e)
         {
            throw new AssertionError(e);
         }
      });
      thread.start();
      return thread;
   }

   private static void assertRefused(RemoteCommand command, Serializable... args) throws Throwable
   {
      try
      {
         command.execute(args);
         fail("An index that isn't finished must not be copied");
      }
      catch (IllegalStateException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("aren't finished"));
      }
   }

   private static void assertAccepted(RemoteCommand prepare) throws Throwable
   {
      Serializable zipName = prepare.execute(new Serializable[0]);

      Files.delete(new File(System.getProperty("java.io.tmpdir"), (String)zipName).toPath());
   }

   /**
    * The commands this node registers, by their name.
    */
   private static Map<String, RemoteCommand> commands(SearchManager searchManager) throws Exception
   {
      Map<String, RemoteCommand> commands = new HashMap<>();
      recoveryRegistering(mock(RPCService.class), searchManager, commands);
      return commands;
   }

   private static IndexRecoveryImpl recoveryRegistering(RPCService rpcService,
                                                        SearchManager searchManager,
                                                        Map<String, RemoteCommand> commands) throws Exception
   {
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> {
         RemoteCommand command = invocation.getArgument(0);
         commands.put(command.getId().split("-")[1], command);
         return command;
      });
      return new IndexRecoveryImpl(rpcService, searchManager);
   }

   /**
    * A search manager whose index is online or offline as told, and as switched.
    */
   private SearchManager searchManager(MultiIndex index, AtomicBoolean online) throws Exception
   {
      SearchManager searchManager = searchManager(index, IndexerIoMode.READ_WRITE);
      when(searchManager.isOnline()).thenAnswer(invocation -> online.get());
      doAnswer(invocation -> {
         online.set(invocation.getArgument(0));
         return null;
      }).when(searchManager).setOnline(anyBoolean(), eq(false), eq(false));
      return searchManager;
   }

   /**
    * A node whose coordinator runs these commands.
    */
   private IndexRecoveryImpl recoveryOfANodeAskingThe(Map<String, RemoteCommand> coordinator) throws Exception
   {
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
      when(rpcService.executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class))).thenAnswer(invocation -> {
         String command = ((RemoteCommand)invocation.getArgument(0)).getId().split("-")[1];
         Object[] arguments = invocation.getRawArguments();
         try
         {
            return coordinator.get(command).execute((Serializable[])arguments[2]);
         }
         catch (IllegalStateException e)
         {
            // As the RPC service tells the failure of a command
            throw new RPCException("Cannot execute the command " + command, e);
         }
      });
      return new IndexRecoveryImpl(rpcService, searchManager(mock(MultiIndex.class), IndexerIoMode.READ_WRITE));
   }

   private IndexRecoveryImpl recoveryFrom(RPCService rpcService) throws Exception
   {
      return new IndexRecoveryImpl(rpcService, searchManager(mock(MultiIndex.class), IndexerIoMode.READ_WRITE));
   }

   /**
    * The service of a node whose coordinator gives these pieces of a copy, then its end.
    */
   private static RPCService coordinator(List<String> commands, byte[]... pieces) throws Exception
   {
      return coordinator(mock(RPCService.class), commands, new HashMap<>(), pieces);
   }

   /**
    * As above, which keeps how each command was asked: its limit, or whether its
    * answer was waited for without one.
    */
   private static RPCService coordinator(RPCService rpcService,
                                         List<String> commands,
                                         Map<String, Object> limits,
                                         byte[]... pieces) throws Exception
   {
      Deque<byte[]> left = new ArrayDeque<>(Arrays.asList(pieces));
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
      Answer<Object> answer = invocation -> {
         String command = ((RemoteCommand)invocation.getArgument(0)).getId().split("-")[1];
         commands.add(command);
         limits.put(command, invocation.getArgument(1));
         switch (command)
         {
            case "prepareIndexesForCopy":
               return "copy.zip";
            case "getCoordinatorAddress":
               return "10.0.0.1";
            case "getAllIndexes":
            case "getIndexFile":
               return left.poll();
            default:
               return true;
         }
      };
      when(rpcService.executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class))).thenAnswer(answer);
      when(rpcService.executeCommandOnCoordinator(any(), anyLong(), any(Serializable[].class))).thenAnswer(answer);
      return rpcService;
   }

   private SearchManager searchManager(MultiIndex index, IndexerIoMode mode) throws Exception
   {
      SearchIndex handler = mock(SearchIndex.class);
      when(handler.getIndex()).thenReturn(index);
      when(handler.getIndexerIoModeHandler()).thenReturn(new IndexerIoModeHandler(mode));
      SearchManager searchManager = mock(SearchManager.class);
      when(searchManager.getWsId()).thenReturn("ws");
      when(searchManager.getIndexDirectory()).thenReturn(indexDirectory);
      when(searchManager.getHandler()).thenReturn(handler);
      when(searchManager.isOnline()).thenReturn(true);
      return searchManager;
   }

   private static RemoteCommand prepareIndexesForCopy(SearchManager searchManager) throws Exception
   {
      return prepareIndexesForCopy(searchManager, new ArrayList<>());
   }

   private static RemoteCommand prepareIndexesForCopy(SearchManager searchManager,
                                                      List<IndexRecoveryImpl> recovery) throws Exception
   {
      List<RemoteCommand> commands = new ArrayList<>();
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> {
         RemoteCommand command = invocation.getArgument(0);
         commands.add(command);
         return command;
      });
      recovery.add(new IndexRecoveryImpl(rpcService, searchManager));
      return commands.stream()
                     .filter(command -> command.getId().contains("prepareIndexesForCopy"))
                     .findFirst()
                     .orElseThrow();
   }
}
