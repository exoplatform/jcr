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
package org.exoplatform.services.jcr.impl.core.query.lucene;

import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.exoplatform.services.jcr.impl.core.query.IndexerIoMode;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;

import junit.framework.TestCase;

/**
 * The state of an index fixed in a folder for a copy of it.
 */
public class TestMultiIndexFixedState extends TestCase
{
   /**
    * A merge factor no test reaches: the indexes stay as they are.
    */
   private static final int NO_MERGE = 1000;

   private File parent;

   private File folder;

   private File state;

   private RealIndexFixture fixture;

   @Override
   protected void setUp() throws Exception
   {
      super.setUp();
      parent = Files.createTempDirectory("fixed-state").toFile();
      folder = new File(parent, "index");
      assertTrue(folder.mkdir());
      state = new File(parent, "state");
      assertTrue(state.mkdir());
   }

   @Override
   protected void tearDown() throws Exception
   {
      if (fixture != null)
      {
         fixture.close();
      }
      DirectoryHelper.removeDirectory(parent);
      super.tearDown();
   }

   public void testTheStateHoldsTheListedIndexesAndTheRootFiles() throws Exception
   {
      fixture = fixture(NO_MERGE);
      Set<String> added = add(5);
      write("queueLastOperationID", "12;node;34");
      write("error.log", "rem " + UUID.randomUUID());
      write("ns_mappings.properties", "prefix=uri");
      // what is no part of the state
      File unlisted = new File(folder, "_99");
      assertTrue(unlisted.mkdir());
      Files.writeString(new File(unlisted, "segments_1").toPath(), "partial");
      assertTrue(new File(folder, "offline").mkdir());
      assertTrue(new File(folder, "spellchecker").mkdir());
      List<String> names = RealIndexFixture.listed(folder);
      assertFalse(names.isEmpty());
      // a file of a listed index being written, as by an optimization
      write(names.get(0) + "/_zz.fdt", "half");

      assertTrue(fixture.index.fixState(state));

      assertEquals(names, RealIndexFixture.listed(state));
      Set<String> expected = new HashSet<>(names);
      expected.addAll(Arrays.asList("indexes", "queueLastOperationID", "error.log", "ns_mappings.properties"));
      assertEquals(expected, new HashSet<>(Arrays.asList(state.list())));
      for (String name : names)
      {
         assertFalse(new File(state, name + "/_zz.fdt").exists());
         assertFalse(new File(state, name + "/write.lock").exists());
      }
      assertEquals(added, RealIndexFixture.documents(state));
      assertEquals("12;node;34", read(state, "queueLastOperationID"));
      assertEquals(read(folder, "error.log"), read(state, "error.log"));
      assertEquals("prefix=uri", read(state, "ns_mappings.properties"));
   }

   public void testTheFilesOfTheIndexesAreLinked() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(2);

      assertTrue(fixture.index.fixState(state));

      int files = 0;
      for (String name : RealIndexFixture.listed(state))
      {
         for (String file : new File(state, name).list())
         {
            assertTrue(file, Files.isSameFile(new File(folder, name + "/" + file).toPath(),
                                              new File(state, name + "/" + file).toPath()));
            files++;
         }
      }
      assertTrue(files > 0);
   }

   public void testTheCachesOfTheParentsAreLinked() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(2);
      fixture.search(true);

      assertTrue(fixture.index.fixState(state));

      List<String> names = RealIndexFixture.listed(state);
      assertTrue(new File(folder, names.get(0) + "/cache.inSegmentParents").isFile());
      for (String name : names)
      {
         String cache = name + "/cache.inSegmentParents";
         assertEquals(cache, new File(folder, cache).isFile(), new File(state, cache).isFile());
      }
   }

   public void testALaterChangeLeavesTheStateAsItIs() throws Exception
   {
      fixture = fixture(3);
      Set<String> added = add(5);
      assertTrue(fixture.index.fixState(state));

      for (String uuid : added)
      {
         fixture.remove(uuid);
      }
      add(30);
      fixture.index.flush();

      assertEquals(added, RealIndexFixture.documents(state));
   }

   public void testTheMarkIsCopiedNotLinked() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(1);
      write("queueLastOperationID", "before");

      assertTrue(fixture.index.fixState(state));
      // written in place, as its writer does
      write("queueLastOperationID", "after");

      assertEquals("before", read(state, "queueLastOperationID"));
   }

   public void testAnEmptyMarkIsCopiedAgain() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(1);
      write("queueLastOperationID", "");
      // the writer of the mark ends while the index waits for it
      fixture.waiting = file -> write("queueLastOperationID", "whole");

      assertTrue(fixture.index.fixState(state));

      assertEquals("whole", read(state, "queueLastOperationID"));
   }

   public void testAMarkThatStaysEmptyIsGivenAsItIs() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(1);
      write("queueLastOperationID", "");
      AtomicInteger waits = new AtomicInteger();
      fixture.waiting = file -> waits.incrementAndGet();

      assertTrue(fixture.index.fixState(state));

      assertEquals("", read(state, "queueLastOperationID"));
      assertEquals(4, waits.get());
   }

   public void testTheIndexIsHeldWhileItsStateIsFixed() throws Exception
   {
      fixture = fixture(NO_MERGE);
      Set<String> added = add(1);
      write("queueLastOperationID", "");
      String later = UUID.randomUUID().toString();
      AtomicReference<Thread> change = new AtomicReference<>();
      AtomicBoolean held = new AtomicBoolean();
      fixture.waiting = file -> {
         if (change.get() == null)
         {
            Thread thread = new Thread(() -> addUnchecked(later));
            change.set(thread);
            thread.start();
            thread.join(500);
            held.set(thread.isAlive());
         }
      };

      assertTrue(fixture.index.fixState(state));
      change.get().join(10000);

      assertTrue("A change waits until the state is fixed", held.get());
      assertFalse(change.get().isAlive());
      assertEquals(added, RealIndexFixture.documents(state));
   }

   public void testTheDocumentsNotYetFlushedAreInTheState() throws Exception
   {
      fixture = fixture(NO_MERGE);
      // they stay in memory
      when(fixture.searchIndex.getMaxVolatileIndexSize()).thenReturn(Long.MAX_VALUE);
      Set<String> added = add(3);
      assertTrue(RealIndexFixture.documents(folder).isEmpty());

      assertTrue(fixture.index.fixState(state));

      assertEquals(added, RealIndexFixture.documents(state));
   }

   public void testAnIndexTheListDoesNotNameIsNotTaken() throws Exception
   {
      fixture = fixture(NO_MERGE);
      add(1);
      String unlisted = fixture.unlistedIndex();

      assertTrue(fixture.index.fixState(state));

      assertTrue(new File(folder, unlisted).isDirectory());
      assertFalse(new File(state, unlisted).exists());
   }

   public void testAnIndexOnlyReadIsNotFixed() throws Exception
   {
      fixture = new RealIndexFixture(folder, IndexerIoMode.READ_ONLY, NO_MERGE);

      assertFalse(fixture.index.fixState(state));

      assertEquals(0, state.list().length);
   }

   /**
    * An index is opened again at a resume of the workspace, and may be while a
    * copy is packed.
    */
   public void testAStartOfTheIndexKeepsACopyBeingPacked() throws Exception
   {
      File packed = new File(parent, "index.index-given-1/_0");
      assertTrue(packed.mkdirs());

      fixture = fixture(NO_MERGE);

      assertTrue(packed.isDirectory());
   }

   private RealIndexFixture fixture(int mergeFactor) throws IOException
   {
      return new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, mergeFactor);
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

   private void addUnchecked(String uuid)
   {
      try
      {
         fixture.add(uuid);
      }
      catch (IOException e)
      {
         throw new AssertionError(e);
      }
   }

   private void write(String name, String content) throws IOException
   {
      Files.writeString(new File(folder, name).toPath(), content);
   }

   private static String read(File directory, String name) throws IOException
   {
      return Files.readString(new File(directory, name).toPath());
   }
}
