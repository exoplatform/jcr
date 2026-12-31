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

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.search.DefaultSimilarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Version;

import org.exoplatform.services.jcr.dataflow.ItemDataConsumer;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.IndexerIoMode;
import org.exoplatform.services.jcr.impl.core.query.IndexerIoModeHandler;
import org.exoplatform.services.jcr.impl.core.query.IndexingTree;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.lucene.directory.FSDirectoryManager;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCService;

import junit.framework.TestCase;

/**
 * The start of a node which copies its index from the coordinator.
 */
public class TestMultiIndexCopyFromCoordinator extends TestCase
{
   private File folder;

   private IndexRecovery indexRecovery;

   private SearchIndex handler;

   private FSDirectoryManager directoryManager;

   @Override
   protected void setUp() throws Exception
   {
      folder = Files.createTempDirectory("index").toFile();
      indexRecovery = mock(IndexRecovery.class);
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(true);

      QueryHandlerContext context = mock(QueryHandlerContext.class);
      when(context.getIndexDirectory()).thenReturn(folder.getAbsolutePath());
      when(context.getIndexRecovery()).thenReturn(indexRecovery);
      when(context.getRPCService()).thenReturn(mock(RPCService.class));
      when(context.isRecoveryFilterUsed()).thenReturn(true);
      when(context.getWorkspacePath(anyBoolean())).thenReturn("ws");

      directoryManager = spy(new FSDirectoryManager());
      directoryManager.init(folder.getAbsolutePath());

      handler = mock(SearchIndex.class);
      when(handler.getContext()).thenReturn(context);
      when(handler.getDirectoryManager()).thenReturn(directoryManager);
      when(handler.getTextAnalyzer()).thenReturn(new KeywordAnalyzer());
      when(handler.getSimilarity()).thenReturn(new DefaultSimilarity());
      when(handler.getCacheSize()).thenReturn(100);
      when(handler.getMaxFieldLength()).thenReturn(100);
      when(handler.getUseCompoundFile()).thenReturn(true);
      when(handler.getTermInfosIndexDivisor()).thenReturn(1);
      when(handler.getMergeFactor()).thenReturn(SearchIndex.DEFAULT_MERGE_FACTOR);
      when(handler.getMinMergeDocs()).thenReturn(SearchIndex.DEFAULT_MIN_MERGE_DOCS);
      when(handler.getMaxMergeDocs()).thenReturn(SearchIndex.DEFAULT_MAX_MERGE_DOCS);
      when(handler.getIndexRecoveryMode()).thenReturn(SearchIndex.INDEX_RECOVERY_MODE_FROM_COORDINATOR);
      when(handler.getIndexRecoveryStrategy()).thenReturn("copy");
   }

   @Override
   protected void tearDown() throws Exception
   {
      DirectoryHelper.removeDirectory(folder);
   }

   /**
    * The index is replaced, the server stops during the copy, and starts again.
    */
   public void testAStopDuringTheCopyThatReplacesAnIndexLeavesAServerThatStarts() throws Exception
   {
      new File(folder, "_0").mkdirs();
      Files.write(new File(folder, "indexes").toPath(), list("_0"));
      when(indexRecovery.getIndexFolderInZip()).thenThrow(new Error("The server stops"));
      try
      {
         multiIndex().createInitialIndex(mock(ItemDataConsumer.class), true);
         fail();
      }
      catch (Error e)
      {
         assertEquals("The server stops", e.getMessage());
      }
      assertFalse(new File(folder, "_0").exists());
      reset(indexRecovery, copy());

      multiIndex().createInitialIndex(mock(ItemDataConsumer.class), true);

      assertTrue(new File(folder, "_1").isDirectory());
   }

   /**
    * A list naming an index that is not there, which a copy made before could
    * leave: the node that writes the index removes the name, and replaces the
    * others.
    */
   public void testAnIndexReplacedWhileItsListNamesAnAbsentOneIsCopied() throws Exception
   {
      // a document, for the flush not to remove the index as empty before it is replaced
      addDocument(new File(folder, "_0"));
      Files.write(new File(folder, "indexes").toPath(), list("_0", "_9"));
      when(indexRecovery.getIndexFolderInZip()).thenReturn(copy());
      MultiIndex index = multiIndex(IndexerIoMode.READ_WRITE);
      try
      {
         assertEquals(Collections.singletonList("_0"), listed());

         index.createInitialIndex(mock(ItemDataConsumer.class), true);

         assertTrue(new File(folder, "_1").isDirectory());
         assertFalse(new File(folder, "_0").exists());
         assertEquals(Collections.singletonList("_1"), listed());
      }
      finally
      {
         index.close();
      }
   }

   public void testAnIndexWhoseListNamesOnlyAbsentIndexesIsCopied() throws Exception
   {
      Files.write(new File(folder, "indexes").toPath(), list("_9"));
      when(indexRecovery.getIndexFolderInZip()).thenReturn(copy());
      MultiIndex index = multiIndex(IndexerIoMode.READ_WRITE);
      try
      {
         index.createInitialIndex(mock(ItemDataConsumer.class), false);

         assertTrue(new File(folder, "_1").isDirectory());
         assertEquals(Collections.singletonList("_1"), listed());
      }
      finally
      {
         index.close();
      }
   }

   public void testANodeThatOnlyReadsTheIndexKeepsItsList() throws Exception
   {
      new File(folder, "_0").mkdirs();
      Files.write(new File(folder, "indexes").toPath(), list("_0", "_9"));

      multiIndex();

      assertEquals(Arrays.asList("_0", "_9"), listed());
   }

   /**
    * The server stops while the folders of the replaced index are removed: the
    * list names them no longer.
    */
   public void testAStopWhileTheReplacedFoldersAreRemovedLeavesAnEmptiedList() throws Exception
   {
      new File(folder, "_0").mkdirs();
      Files.write(new File(folder, "indexes").toPath(), list("_0"));
      MultiIndex index = multiIndex();
      doThrow(new Error("The server stops")).when(directoryManager).delete("_0");
      try
      {
         index.createInitialIndex(mock(ItemDataConsumer.class), true);
         fail();
      }
      catch (Error e)
      {
         assertEquals("The server stops", e.getMessage());
      }

      assertEquals(Collections.emptyList(), listed());
   }

   public void testWhatAnEarlierCopyLeftIsRemovedAtEveryStart() throws Exception
   {
      new File(folder, "index-recovery-coordinator.tmp/_0").mkdirs();
      File archive = new File(folder, "index-recovery-coordinator.zip");
      Files.write(archive.toPath(), new byte[]{1});

      // a start which asks for no copy
      multiIndex();

      assertFalse(new File(folder, "index-recovery-coordinator.tmp").exists());
      assertFalse(archive.exists());
   }

   private MultiIndex multiIndex() throws IOException
   {
      return multiIndex(IndexerIoMode.READ_ONLY);
   }

   private MultiIndex multiIndex(IndexerIoMode mode) throws IOException
   {
      return new MultiIndex(handler, mock(IndexingTree.class), new IndexerIoModeHandler(mode), new IndexInfos(),
         new DefaultIndexUpdateMonitor());
   }

   private static void addDocument(File indexFolder) throws IOException
   {
      Document document = new Document();
      document.add(new Field(FieldNames.UUID, "uuid", Field.Store.YES, Field.Index.NOT_ANALYZED));
      // a field of the format indexes have now, for the start not to migrate it
      document.add(new Field(FieldNames.LOCAL_NAME, "node", Field.Store.NO, Field.Index.NOT_ANALYZED));
      try (Directory directory = FSDirectory.open(indexFolder);
         IndexWriter writer = new IndexWriter(directory,
            new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())))
      {
         writer.addDocument(document);
      }
   }

   /**
    * The indexes the list of the index folder names.
    */
   private List<String> listed() throws IOException
   {
      List<String> names = new ArrayList<>();
      try (DataInputStream in = new DataInputStream(Files.newInputStream(new File(folder, "indexes").toPath())))
      {
         in.readInt();
         for (int i = in.readInt(); i > 0; i--)
         {
            names.add(in.readUTF());
         }
      }
      return names;
   }

   private static void reset(IndexRecovery indexRecovery, InputStream copy) throws Exception
   {
      org.mockito.Mockito.reset(indexRecovery);
      when(indexRecovery.checkIndexReady(anyLong())).thenReturn(true);
      when(indexRecovery.getIndexFolderInZip()).thenReturn(copy);
   }

   /**
    * The copy of a coordinator whose index is "_1", which is empty.
    */
   private static InputStream copy() throws IOException
   {
      File index = Files.createTempDirectory("copied").toFile();
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(bytes))
      {
         try (Directory directory = FSDirectory.open(index))
         {
            new IndexWriter(directory, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())).close();
         }
         zip.putNextEntry(new ZipEntry("/_1/"));
         zip.closeEntry();
         for (File file : index.listFiles())
         {
            zip.putNextEntry(new ZipEntry("/_1/" + file.getName()));
            zip.write(Files.readAllBytes(file.toPath()));
            zip.closeEntry();
         }
         zip.putNextEntry(new ZipEntry("/indexes"));
         zip.write(list("_1"));
         zip.closeEntry();
      }
      finally
      {
         DirectoryHelper.removeDirectory(index);
      }
      return new ByteArrayInputStream(bytes.toByteArray());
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
}
