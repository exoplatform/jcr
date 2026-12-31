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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.jcr.RepositoryException;

import junit.framework.TestCase;

import org.exoplatform.services.jcr.impl.core.query.lucene.MultiIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;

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
      for (File file : indexDirectory.listFiles())
      {
         Files.delete(file.toPath());
      }
      Files.delete(indexDirectory.toPath());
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

   public void testACopyWhoseFirstPieceIsNullIsRefused() throws Exception
   {
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(new ArrayList<>()));

      try
      {
         recovery.getIndexFolderInZip();
         fail("A copy that gives nothing must be refused");
      }
      catch (RepositoryException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("copy.zip"));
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
      Deque<byte[]> left = new ArrayDeque<>(Arrays.asList(pieces));
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
      when(rpcService.executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class))).thenAnswer(invocation -> {
         String command = ((RemoteCommand)invocation.getArgument(0)).getId().split("-")[1];
         commands.add(command);
         switch (command)
         {
            case "prepareIndexesForCopy":
               return "copy.zip";
            case "getAllIndexes":
               return left.poll();
            default:
               return true;
         }
      });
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
