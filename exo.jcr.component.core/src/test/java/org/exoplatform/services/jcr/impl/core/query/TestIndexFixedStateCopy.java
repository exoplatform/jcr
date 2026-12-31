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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.services.jcr.config.ContainerEntry;
import org.exoplatform.services.jcr.config.QueryHandlerEntry;
import org.exoplatform.services.jcr.config.QueryHandlerParams;
import org.exoplatform.services.jcr.config.RepositoryEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.core.nodetype.NodeTypeDataManager;
import org.exoplatform.services.jcr.impl.core.NamespaceRegistryImpl;
import org.exoplatform.services.jcr.impl.core.query.lucene.MultiIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.RealIndexFixture;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.dataflow.persistent.WorkspacePersistentDataManager;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;

import junit.framework.TestCase;

/**
 * The copy of an index, packed from a state of it fixed beside its folder.
 */
public class TestIndexFixedStateCopy extends TestCase
{
   private interface Packing
   {
      void on(File folder) throws Exception;
   }

   private File parent;

   private File folder;

   private RealIndexFixture fixture;

   private final List<File> zips = Collections.synchronizedList(new ArrayList<>());

   private IndexRecoveryImpl recovery;

   private final Map<String, RemoteCommand> commands = new HashMap<>();

   @Override
   protected void setUp() throws Exception
   {
      super.setUp();
      parent = Files.createTempDirectory("index-state").toFile();
      folder = new File(parent, "index");
      assertTrue(folder.mkdir());
   }

   @Override
   protected void tearDown() throws Exception
   {
      if (fixture != null)
      {
         fixture.close();
      }
      for (File zip : zips)
      {
         zip.delete();
      }
      DirectoryHelper.removeDirectory(parent);
      super.tearDown();
   }

   /**
    * Changes, flushes and merges go on while copies are taken: each copy holds
    * every document that was there before it was asked.
    */
   public void testCopiesTakenWhileTheIndexChangesHoldWhatWasThere() throws Throwable
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 3);
      RemoteCommand prepare = prepare(searchManager(fixture.searchIndex), null);
      Set<String> kept = Collections.synchronizedSet(new HashSet<>());
      AtomicBoolean stop = new AtomicBoolean();
      AtomicReference<Throwable> failure = new AtomicReference<>();
      Thread changes = new Thread(() -> {
         try
         {
            List<String> passing = new ArrayList<>();
            while (!stop.get())
            {
               String uuid = UUID.randomUUID().toString();
               fixture.add(uuid);
               kept.add(uuid);
               // a copy takes the index between two changes, which don't pile up meanwhile
               Thread.sleep(1);
               String other = UUID.randomUUID().toString();
               fixture.add(other);
               passing.add(other);
               Thread.sleep(1);
               if (passing.size() > 5)
               {
                  fixture.remove(passing.remove(0));
                  Thread.sleep(1);
               }
            }
         }
         catch (Throwable e)
         {
            failure.set(e);
         }
      });
      changes.start();
      try
      {
         for (int wait = 0; kept.size() < 10 && wait < 3000; wait++)
         {
            Thread.sleep(10);
         }
         int before = kept.size();
         for (int copy = 0; copy < 40; copy++)
         {
            Set<String> there;
            synchronized (kept)
            {
               there = new HashSet<>(kept);
            }
            File unpacked = unpack(copy(prepare));
            try
            {
               Set<String> documents = RealIndexFixture.documents(unpacked);
               documents.retainAll(there);
               assertEquals("copy " + copy, there.size(), documents.size());
            }
            finally
            {
               DirectoryHelper.removeDirectory(unpacked);
            }
         }
         assertTrue("The index changed while it was copied", kept.size() > before);
      }
      finally
      {
         stop.set(true);
         changes.join(30000);
      }

      assertNull(failure.get());
   }

   public void testTheCopyIsPackedFromItsStateWithoutHoldingTheIndex() throws Throwable
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 1000);
      Set<String> added = add(3);
      List<File> packed = new ArrayList<>();
      List<Boolean> counted = new ArrayList<>();
      RemoteCommand prepare = prepare(searchManager(fixture.searchIndex), state -> {
         packed.add(state);
         counted.add(recovery.isPreparingACopy());
         Thread meanwhile = new Thread(() -> {
            try
            {
               fixture.add(UUID.randomUUID().toString());
               fixture.search(false);
            }
            catch (IOException e)
            {
               throw new AssertionError(e);
            }
         });
         meanwhile.start();
         meanwhile.join(10000);
         assertFalse("The index changes and answers while the copy is packed", meanwhile.isAlive());
      });

      File unpacked = unpack(copy(prepare));
      try
      {
         assertEquals(added, RealIndexFixture.documents(unpacked));
      }
      finally
      {
         DirectoryHelper.removeDirectory(unpacked);
      }
      assertEquals(1, packed.size());
      assertEquals(parent.getAbsoluteFile(), packed.get(0).getParentFile());
      assertTrue(packed.get(0).getName().startsWith("index.index-given-"));
      assertEquals("The marks are written again once the state is taken", List.of(false), counted);
      assertNothingLeft();
   }

   public void testTwoCopiesAtOnce() throws Throwable
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 1000);
      Set<String> added = add(3);
      CyclicBarrier both = new CyclicBarrier(2);
      Set<File> packed = Collections.synchronizedSet(new HashSet<>());
      RemoteCommand prepare = prepare(searchManager(fixture.searchIndex), state -> {
         packed.add(state);
         both.await(10, TimeUnit.SECONDS);
      });
      AtomicReference<Throwable> failure = new AtomicReference<>();
      List<File> copied = Collections.synchronizedList(new ArrayList<>());
      Runnable asking = () -> {
         try
         {
            copied.add(copy(prepare));
         }
         catch (Throwable e)
         {
            failure.set(e);
         }
      };
      Thread first = new Thread(asking);
      Thread second = new Thread(asking);
      first.start();
      second.start();
      first.join(30000);
      second.join(30000);

      assertNull(failure.get());
      assertEquals(2, packed.size());
      assertEquals(2, copied.size());
      for (File zip : copied)
      {
         File unpacked = unpack(zip);
         try
         {
            assertEquals(added, RealIndexFixture.documents(unpacked));
         }
         finally
         {
            DirectoryHelper.removeDirectory(unpacked);
         }
      }
      assertNothingLeft();
   }

   public void testAPackThatFailsLeavesNoFolder() throws Throwable
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 1000);
      add(1);
      RemoteCommand prepare = prepare(searchManager(fixture.searchIndex), state -> {
         throw new IOException("disk full");
      });

      try
      {
         prepare.execute(new Serializable[0]);
         fail("The packing must fail");
      }
      catch (IOException e)
      {
         assertEquals("disk full", e.getMessage());
      }

      assertNothingLeft();
      assertFalse(recovery.isPreparingACopy());
   }

   public void testTheLiveFolderIsPackedWhenNoLinkCanBeMade() throws Throwable
   {
      assertTheLiveFolderIsPacked(new FileSystemException("state", "index", "Invalid cross-device link"));
   }

   public void testTheLiveFolderIsPackedWhenTheFileSystemHasNoLink() throws Throwable
   {
      assertTheLiveFolderIsPacked(new UnsupportedOperationException());
   }

   public void testLinksMadeBeforeAFailureAreRemovedAndTheLiveFolderIsPacked() throws Throwable
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 1000);
      Set<String> added = add(3);
      // an empty file at the root is copied again: the links are made by then
      Files.createFile(new File(folder, "queueLastOperationID").toPath());
      List<Integer> linked = new ArrayList<>();
      fixture.waiting = file -> {
         linked.add(linkedFiles());
         throw new FileSystemException(file.toString(), null, "No space left on device");
      };
      List<File> packed = new ArrayList<>();
      List<Boolean> counted = new ArrayList<>();
      RemoteCommand prepare = prepare(searchManager(fixture.searchIndex), state -> {
         packed.add(state);
         counted.add(recovery.isPreparingACopy());
      });

      File unpacked = unpack(copy(prepare));
      try
      {
         assertEquals(added, RealIndexFixture.documents(unpacked));
      }
      finally
      {
         DirectoryHelper.removeDirectory(unpacked);
      }
      assertEquals(1, linked.size());
      assertTrue(linked.get(0) > 0);
      assertEquals(List.of(folder), packed);
      assertEquals(List.of(true), counted);
      assertNothingLeft();
      assertFalse(recovery.isPreparingACopy());
   }

   public void testAMissingFileFailsTheCopy() throws Throwable
   {
      Files.writeString(new File(folder, "indexes").toPath(), "segments");
      MultiIndex index = mock(MultiIndex.class);
      when(index.fixState(any())).thenThrow(new NoSuchFileException("_0/_1.fdt"));
      RemoteCommand prepare = prepare(searchManager(searchIndex(index)), null);

      try
      {
         prepare.execute(new Serializable[0]);
         fail("A file of the index that is missing is a fault");
      }
      catch (NoSuchFileException e)
      {
         assertEquals("_0/_1.fdt", e.getFile());
      }

      verify(index, never()).flush();
      assertNothingLeft();
      assertFalse(recovery.isPreparingACopy());
   }

   public void testTheMarksAreNotWrittenWhileTheIndexIsSwitchedOffByACall() throws Throwable
   {
      SearchManager searchManager = searchManager(searchIndex(mock(MultiIndex.class)));
      AtomicBoolean online = new AtomicBoolean(true);
      when(searchManager.isOnline()).thenAnswer(invocation -> online.get());
      doAnswer(invocation -> {
         online.set(invocation.getArgument(0));
         return null;
      }).when(searchManager).setOnline(anyBoolean(), eq(false), eq(false));
      prepare(searchManager, null);

      commands.get("changeIndexMode").execute(new Serializable[]{false});
      assertTrue(recovery.isPreparingACopy());

      commands.get("changeIndexMode").execute(new Serializable[]{true});
      assertFalse(recovery.isPreparingACopy());
   }

   public void testTheStatesLeftByAStopAreRemovedWhenTheWorkspaceStarts() throws Exception
   {
      File left = new File(parent, "index.index-given-123");
      assertTrue(new File(left, "_0").mkdirs());
      Files.writeString(new File(left, "_0/_1.fdt").toPath(), "linked");
      File ofAnotherIndex = new File(parent, "index_system.index-given-4");
      assertTrue(ofAnotherIndex.mkdir());
      File reindexing = new File(parent, "index-async-reindexing");
      assertTrue(reindexing.mkdir());

      startWorkspace();

      assertFalse(left.exists());
      assertTrue(ofAnotherIndex.isDirectory());
      assertTrue(reindexing.isDirectory());
      assertTrue(folder.isDirectory());
   }

   public void testAStateLeftThatCannotBeReadKeepsNoWorkspaceFromStarting() throws Exception
   {
      File left = new File(parent, "index.index-given-123");
      assertTrue(new File(left, "_0").mkdirs());
      assertTrue(left.setReadable(false));
      try
      {
         if (left.list() != null)
         {
            // the account of the tests reads it all the same, as root does
            return;
         }

         startWorkspace();

         assertTrue(left.exists());
      }
      finally
      {
         left.setReadable(true);
      }
   }

   /**
    * Builds the search manager of a workspace whose index folder is the one of the
    * test.
    */
   private void startWorkspace() throws Exception
   {
      ExoContainerContext context = mock(ExoContainerContext.class);
      when(context.getName()).thenReturn("ws");
      WorkspaceEntry workspace = mock(WorkspaceEntry.class);
      when(workspace.getName()).thenReturn("ws");
      when(workspace.getUniqueName()).thenReturn("repository_ws");
      when(workspace.getContainer()).thenReturn(mock(ContainerEntry.class));
      RepositoryEntry repository = mock(RepositoryEntry.class);
      when(repository.getName()).thenReturn("repository");
      when(repository.getSystemWorkspaceName()).thenReturn("system");
      QueryHandlerEntry config = mock(QueryHandlerEntry.class);
      when(config.getParameterValue(eq(QueryHandlerParams.PARAM_INDEX_DIR), isNull())).thenReturn(folder.getPath());
      NamespaceRegistryImpl namespaces = mock(NamespaceRegistryImpl.class);
      when(namespaces.getNamespacePrefixByURI(anyString())).thenReturn("jcr");

      new SearchManager(context, workspace, repository, null, config, namespaces, mock(NodeTypeDataManager.class),
         mock(WorkspacePersistentDataManager.class), null, null, null, mock(RepositoryIndexSearcherHolder.class), null,
         null);
   }

   private void assertTheLiveFolderIsPacked(Exception noLink) throws Throwable
   {
      Files.writeString(new File(folder, "indexes").toPath(), "segments");
      MultiIndex index = mock(MultiIndex.class);
      when(index.fixState(any())).thenThrow(noLink);
      List<File> packed = new ArrayList<>();
      List<Boolean> counted = new ArrayList<>();
      RemoteCommand prepare = prepare(searchManager(searchIndex(index)), state -> {
         packed.add(state);
         counted.add(recovery.isPreparingACopy());
      });

      copy(prepare);

      assertEquals(List.of(folder), packed);
      assertEquals("The marks are not written until the live folder is packed", List.of(true), counted);
      verify(index).flush();
      assertNothingLeft();
      assertFalse(recovery.isPreparingACopy());
   }

   /**
    * The number of files of indexes that the states beside the index folder hold.
    */
   private int linkedFiles()
   {
      int files = 0;
      for (File state : parent.listFiles((directory, name) -> name.startsWith("index.index-given-")))
      {
         for (File index : state.listFiles(File::isDirectory))
         {
            files += index.list().length;
         }
      }
      return files;
   }

   private void assertNothingLeft()
   {
      assertEquals(Arrays.asList("index"), Arrays.asList(parent.list()));
   }

   private Set<String> add(int count) throws IOException
   {
      Set<String> added = new HashSet<>();
      for (int i = 0; i < count; i++)
      {
         String uuid = UUID.randomUUID().toString();
         fixture.add(uuid);
         added.add(uuid);
      }
      return added;
   }

   private File copy(RemoteCommand prepare) throws Throwable
   {
      String name = (String)prepare.execute(new Serializable[0]);
      File zip = new File(System.getProperty("java.io.tmpdir"), name);
      zips.add(zip);
      return zip;
   }

   private File unpack(File zip) throws IOException
   {
      File unpacked = Files.createTempDirectory("unpacked").toFile();
      DirectoryHelper.uncompressDirectory(zip, unpacked);
      return unpacked;
   }

   private static SearchIndex searchIndex(MultiIndex index)
   {
      SearchIndex searchIndex = mock(SearchIndex.class);
      when(searchIndex.getIndex()).thenReturn(index);
      when(searchIndex.getIndexerIoModeHandler()).thenReturn(new IndexerIoModeHandler(IndexerIoMode.READ_WRITE));
      return searchIndex;
   }

   private SearchManager searchManager(SearchIndex searchIndex) throws Exception
   {
      SearchManager searchManager = mock(SearchManager.class);
      when(searchManager.getWsId()).thenReturn("ws");
      when(searchManager.getIndexDirectory()).thenReturn(folder);
      when(searchManager.getHandler()).thenReturn(searchIndex);
      when(searchManager.isOnline()).thenReturn(true);
      return searchManager;
   }

   /**
    * The command which prepares a copy, of a recovery which calls the given hook
    * before it packs a folder.
    */
   private RemoteCommand prepare(SearchManager searchManager, Packing packing) throws Exception
   {
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> {
         RemoteCommand command = invocation.getArgument(0);
         commands.put(command.getId().split("-")[1], command);
         return command;
      });
      recovery = new IndexRecoveryImpl(rpcService, searchManager)
      {
         @Override
         String pack(File state) throws IOException
         {
            if (packing != null)
            {
               try
               {
                  packing.on(state);
               }
               catch (IOException e)
               {
                  throw e;
               }
               catch (Exception e)
               {
                  throw new AssertionError(e);
               }
            }
            return super.pack(state);
         }
      };
      return commands.get("prepareIndexesForCopy");
   }
}
