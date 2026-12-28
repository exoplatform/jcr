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

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.jcr.RepositoryException;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.IndexInput;
import org.apache.lucene.store.RAMDirectory;
import org.apache.lucene.util.Version;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCService;

import junit.framework.TestCase;

public class TestIndexCopyFromCoordinator extends TestCase
{
   private File indexDirectory;

   private IndexRecovery indexRecovery;

   private RPCService rpcService;

   @Override
   protected void setUp() throws Exception
   {
      indexDirectory = Files.createTempDirectory("index").toFile();
      indexRecovery = mock(IndexRecovery.class);
      rpcService = mock(RPCService.class);
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(true);
   }

   @Override
   protected void tearDown() throws Exception
   {
      DirectoryHelper.removeDirectory(indexDirectory);
   }

   public void testACutCopyIsAskedAgain() throws Exception
   {
      byte[] whole = zip("_0/segments", "of the coordinator", "indexes", "_0");
      InputStream lost = new InputStream()
      {
         @Override
         public int read() throws IOException
         {
            throw new IOException("The coordinator has left");
         }
      };
      when(indexRecovery.getIndexFolderInZip()).thenReturn(lost, new ByteArrayInputStream(whole));

      assertTrue(copy().copy());

      assertEquals("of the coordinator", content("_0/segments"));
      assertListed("_0");
      // the coordinator is asked again whether it is ready, and switched off and on for each copy
      verify(indexRecovery, times(2)).checkIndexReady(anyLong());
      verify(indexRecovery, times(2)).setIndexOffline();
      verify(indexRecovery, times(2)).setIndexOnline();
      assertNoUnfinishedCopy();
   }

   public void testACopyCutBetweenTwoEntriesIsRefused() throws Exception
   {
      byte[] whole = zip("indexes", "_0", "_0/segments", "of the coordinator", "_0/more", "of it");
      // Without its last entry and the central directory: it holds its list and the index it names
      byte[] cut = Arrays.copyOf(whole, lastEntry(whole));
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(cut),
         new ByteArrayInputStream(cut), new ByteArrayInputStream(cut));

      try
      {
         copy().copy();
         fail("A cut copy must be refused");
      }
      catch (IOException e)
      {
         assertFalse(new File(indexDirectory, "_0").exists());
      }
      verify(indexRecovery, times(3)).getIndexFolderInZip();
      assertNoUnfinishedCopy();
   }

   public void testANodeThatHasBecomeTheCoordinatorAsksNoOtherCopy() throws Exception
   {
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(new byte[]{1}));
      when(rpcService.isCoordinator()).thenReturn(true);

      try
      {
         copy().copy();
         fail("The failure must be told");
      }
      catch (IOException e)
      {
         verify(indexRecovery).getIndexFolderInZip();
      }
   }

   public void testACoordinatorThatIsNotReadyIsAskedForNoCopy() throws Exception
   {
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(false);

      assertFalse(copy().copy());

      // the copy has other tries, it waits no longer than the short limit
      verify(indexRecovery).checkIndexReady(30000);
      verify(indexRecovery, never()).getIndexFolderInZip();
      verify(indexRecovery, never()).setIndexOffline();
   }

   public void testAFirstQuestionThatFailsIsAskedAgain() throws Exception
   {
      when(indexRecovery.checkIndexReady(anyLong())).thenThrow(new RepositoryException("No answer")).thenReturn(true);
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(zip("_0/segments", "s", "indexes", "_0")));

      assertTrue(copy().copy());

      verify(indexRecovery, times(2)).checkIndexReady(anyLong());
      assertListed("_0");
   }

   public void testACoordinatorNotReadyAfterTheFirstTryIsAskedAgain() throws Exception
   {
      // no answer, then not ready, then ready
      when(indexRecovery.checkIndexReady(anyLong())).thenThrow(new RepositoryException("No answer")).thenReturn(false, true);
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(zip("_0/segments", "s", "indexes", "_0")));

      assertTrue(copy().copy());

      verify(indexRecovery, times(3)).checkIndexReady(anyLong());
   }

   public void testTheIndexIsBuiltAfterThreeTries() throws Exception
   {
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(true, false, false, true);
      InputStream lost = new ByteArrayInputStream(new byte[]{1});
      when(indexRecovery.getIndexFolderInZip()).thenReturn(lost);
      IndexCopyFromCoordinator copy = copy();
      copy.retryPause = 200;
      long start = System.currentTimeMillis();

      try
      {
         copy.copy();
         fail("The index must then be built from the content");
      }
      catch (RepositoryException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains("no index to give"));
      }

      verify(indexRecovery, times(3)).checkIndexReady(anyLong());
      // a pause between two tries
      assertTrue(System.currentTimeMillis() - start >= 400);
   }

   public void testTheListOfIndexesIsMovedInLast() throws Exception
   {
      List<String> entries = new ArrayList<>();
      // Enough of them for the folder not to list "indexes" last by chance, and
      // in the middle of the archive for its order not to decide
      for (int i = 0; i < 40; i++)
      {
         entries.add("_" + i + "/segments");
      }
      entries.add(20, "indexes");
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(zip(entries)));
      List<String> moved = new ArrayList<>();

      new IndexCopyFromCoordinator(indexRecovery, rpcService, true, indexDirectory, "indexes")
      {
         @Override
         void move(File source, File target) throws IOException
         {
            moved.add(target.getName());
            super.move(source, target);
         }
      }.copy();

      assertEquals(41, moved.size());
      assertEquals("indexes", moved.get(moved.size() - 1));
   }

   /**
    * A server stopped while it moved the copy in starts with no list of indexes,
    * and copies again over what it had received.
    */
   public void testACopyStoppedWhileItIsMovedInIsCopiedAgain() throws Exception
   {
      byte[] whole = zip("_0/segments", "of the coordinator", "_1/segments", "too", "indexes", "_0 _1");
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(whole),
         new ByteArrayInputStream(whole));
      IndexCopyFromCoordinator stopped =
         new IndexCopyFromCoordinator(indexRecovery, rpcService, true, indexDirectory, "indexes")
         {
            private int moves;

            @Override
            void move(File source, File target) throws IOException
            {
               if (++moves == 2)
               {
                  throw new Error("The server stops");
               }
               super.move(source, target);
            }
         };
      try
      {
         stopped.copy();
         fail();
      }
      catch (Error e)
      {
         assertFalse(new File(indexDirectory, "indexes").exists());
      }

      // A stop leaves the folder of its unfinished copy
      write(IndexCopyFromCoordinator.UNFINISHED + "/_1/segments", "left by the stop");

      assertTrue(copy().copy());

      assertEquals("of the coordinator", content("_0/segments"));
      assertEquals("too", content("_1/segments"));
      assertListed("_0", "_1");
   }

   public void testTheOfflineIndexOfThisNodeIsKept() throws Exception
   {
      write("offline/segments", "of this node");
      when(indexRecovery.getIndexFolderInZip())
         .thenReturn(new ByteArrayInputStream(zip("offline/segments", "of the coordinator", "indexes", "")));

      assertTrue(copy().copy());

      assertEquals("of this node", content("offline/segments"));
   }

   public void testWhatAStoppedServerLeftIsRemoved() throws Exception
   {
      write(IndexCopyFromCoordinator.UNFINISHED + "/_0/segments", "half");
      // the archive, a name former versions left too
      write(IndexCopyFromCoordinator.ARCHIVE, "half");

      IndexCopyFromCoordinator.removeUnfinished(indexDirectory);

      assertNoUnfinishedCopy();
      assertFalse(new File(indexDirectory, IndexCopyFromCoordinator.ARCHIVE).exists());
   }

   public void testACopyThatLacksAnIndexItsListNamesIsRefused() throws Exception
   {
      assertRefused(zip("_0/segments", "s", "indexes", "_0 _1"), "_1");
   }

   /**
    * A merge of the coordinator removes the files of an index before its folder.
    */
   public void testACopyWhoseListedIndexFolderIsEmptyIsRefused() throws Exception
   {
      assertRefused(zip("_0/segments", "s", "_1/", "", "indexes", "_0 _1"), "_1");

      verify(indexRecovery, times(3)).getIndexFolderInZip();
   }

   public void testACopyWithoutTheListOfIndexesIsRefused() throws Exception
   {
      assertRefused(zip("_0/segments", "s"), "no list");
   }

   public void testACopyWhoseListOfIndexesIsCutIsRefused() throws Exception
   {
      // half written: its count without its names
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(zip("_0/segments", "s", "cut", "")),
         new ByteArrayInputStream(zip("_0/segments", "s", "cut", "")),
         new ByteArrayInputStream(zip("_0/segments", "s", "cut", "")));
      try
      {
         copy().copy();
         fail("A list that can't be read must be refused");
      }
      catch (IOException e)
      {
         assertFalse(new File(indexDirectory, "_0").exists());
      }
   }

   private void assertRefused(byte[] copy, String reason) throws Exception
   {
      when(indexRecovery.getIndexFolderInZip()).thenReturn(new ByteArrayInputStream(copy),
         new ByteArrayInputStream(copy), new ByteArrayInputStream(copy));

      try
      {
         copy().copy();
         fail("A copy that lacks an index must be refused");
      }
      catch (IOException e)
      {
         assertTrue(e.getMessage(), e.getMessage().contains(reason));
      }
      assertFalse(new File(indexDirectory, "_0").exists());
      assertNoUnfinishedCopy();
   }

   /**
    * What the coordinator's folder holds of its own unfinished copies and its
    * redo log come with its copy, and aren't moved in.
    */
   public void testALeftoverOfTheCoordinatorIsNotMovedIn() throws Exception
   {
      when(indexRecovery.getIndexFolderInZip())
         .thenReturn(new ByteArrayInputStream(zip(IndexCopyFromCoordinator.ARCHIVE, "former",
            IndexCopyFromCoordinator.UNFINISHED + "/_9/segments", "former", "redo.log", "of the coordinator",
            "_0/segments", "s", "indexes", "_0")));

      assertTrue(copy().copy());

      assertListed("_0");
      assertNoUnfinishedCopy();
      assertFalse(new File(indexDirectory, IndexCopyFromCoordinator.ARCHIVE).exists());
      assertFalse(new File(indexDirectory, "redo.log").exists());
   }

   public void testAnArchiveThatCannotBeCreatedIsAFailedTry() throws Exception
   {
      when(indexRecovery.getIndexFolderInZip()).thenAnswer(invocation -> {
         // a folder where the archive is to be written
         new File(indexDirectory, IndexCopyFromCoordinator.ARCHIVE).mkdir();
         return new ByteArrayInputStream(new byte[]{1});
      });

      try
      {
         copy().copy();
         fail("The failure must be told");
      }
      catch (IOException e)
      {
         verify(indexRecovery, times(3)).getIndexFolderInZip();
      }
   }

   private IndexCopyFromCoordinator copy()
   {
      IndexCopyFromCoordinator copy =
         new IndexCopyFromCoordinator(indexRecovery, rpcService, true, indexDirectory, "indexes");
      copy.retryPause = 10;
      return copy;
   }

   private void assertNoUnfinishedCopy()
   {
      assertFalse(new File(indexDirectory, IndexCopyFromCoordinator.UNFINISHED).exists());
   }

   private void write(String path, String content) throws IOException
   {
      File file = new File(indexDirectory, path);
      file.getParentFile().mkdirs();
      Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
   }

   private void assertListed(String... names) throws IOException
   {
      assertTrue(Arrays.equals(list(String.join(" ", names)), Files.readAllBytes(new File(indexDirectory, "indexes").toPath())));
   }

   /**
    * The file which lists the indexes of an index folder.
    */
   private static byte[] list(String names) throws IOException
   {
      String[] listed = names.isEmpty() ? new String[0] : names.split(" ");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (DataOutputStream out = new DataOutputStream(bytes))
      {
         out.writeInt(listed.length);
         out.writeInt(listed.length);
         for (String name : listed)
         {
            out.writeUTF(name);
         }
      }
      return bytes.toByteArray();
   }

   private String content(String path) throws IOException
   {
      return new String(Files.readAllBytes(new File(indexDirectory, path).toPath()), StandardCharsets.UTF_8);
   }

   /**
    * A copy as the coordinator packs it: the names of its entries, each followed
    * by its content. The content of "indexes" is the names it lists; "cut" stands
    * for a list of which only the start was written. A "segments" entry makes its
    * folder an index: the files of a real, empty one follow it.
    */
   private static byte[] zip(String... namesAndContents) throws IOException
   {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(bytes))
      {
         for (int i = 0; i < namesAndContents.length; i += 2)
         {
            String name = namesAndContents[i];
            zip.putNextEntry(new ZipEntry("/" + (name.equals("cut") ? "indexes" : name)));
            zip.write(name.equals("indexes") ? list(namesAndContents[i + 1])
               : name.equals("cut") ? new byte[]{0, 0, 0, 1, 0, 0, 0, 2}
                  : namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (name.endsWith("/segments"))
            {
               String folder = name.substring(0, name.lastIndexOf('/') + 1);
               for (Map.Entry<String, byte[]> file : emptyIndex().entrySet())
               {
                  zip.putNextEntry(new ZipEntry("/" + folder + file.getKey()));
                  zip.write(file.getValue());
                  zip.closeEntry();
               }
            }
         }
      }
      return bytes.toByteArray();
   }

   /**
    * The files of an empty index, as Lucene writes them.
    */
   private static Map<String, byte[]> emptyIndex() throws IOException
   {
      Map<String, byte[]> files = new LinkedHashMap<>();
      try (Directory directory = new RAMDirectory())
      {
         new IndexWriter(directory, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())).close();
         for (String name : directory.listAll())
         {
            try (IndexInput in = directory.openInput(name))
            {
               byte[] content = new byte[(int) in.length()];
               in.readBytes(content, 0, content.length);
               files.put(name, content);
            }
         }
      }
      return files;
   }

   private static byte[] zip(List<String> names) throws IOException
   {
      List<String> namesAndContents = new ArrayList<>();
      for (String name : names)
      {
         namesAndContents.add(name);
         namesAndContents.add(name.equals("indexes") ? "" : name);
      }
      return zip(namesAndContents.toArray(new String[0]));
   }

   /**
    * Where the header of the last entry starts.
    */
   private static int lastEntry(byte[] zip)
   {
      for (int i = zip.length - 4; i >= 0; i--)
      {
         if (zip[i] == 'P' && zip[i + 1] == 'K' && zip[i + 2] == 3 && zip[i + 3] == 4)
         {
            return i;
         }
      }
      throw new IllegalStateException("No entry");
   }
}
