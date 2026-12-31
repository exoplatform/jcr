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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.index.CheckIndex;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.search.DefaultSimilarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import org.exoplatform.services.jcr.impl.core.query.IndexerIoMode;
import org.exoplatform.services.jcr.impl.core.query.IndexerIoModeHandler;
import org.exoplatform.services.jcr.impl.core.query.IndexingTree;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.lucene.directory.FSDirectoryManager;

/**
 * A real index on a folder, for the tests of its copy: the documents are written
 * through the index itself, so that each change flushes an index and, with a
 * small merge factor, merges replace them.
 */
public class RealIndexFixture implements Closeable
{
   /**
    * What to do while the index waits for the writer of a file it copies.
    */
   public interface Waiting
   {
      void on(Path file) throws Exception;
   }

   public final SearchIndex searchIndex;

   public final MultiIndex index;

   public volatile Waiting waiting;

   public RealIndexFixture(File folder, IndexerIoMode mode, int mergeFactor) throws IOException
   {
      QueryHandlerContext context = mock(QueryHandlerContext.class);
      when(context.getIndexDirectory()).thenReturn(folder.getAbsolutePath());
      when(context.getWorkspacePath(anyBoolean())).thenReturn("ws");

      FSDirectoryManager directoryManager = new FSDirectoryManager();
      directoryManager.init(folder.getAbsolutePath());

      searchIndex = mock(SearchIndex.class);
      when(searchIndex.getContext()).thenReturn(context);
      when(searchIndex.getDirectoryManager()).thenReturn(directoryManager);
      when(searchIndex.getTextAnalyzer()).thenReturn(new KeywordAnalyzer());
      when(searchIndex.getSimilarity()).thenReturn(new DefaultSimilarity());
      when(searchIndex.getCacheSize()).thenReturn(100);
      when(searchIndex.getMaxFieldLength()).thenReturn(100);
      when(searchIndex.getTermInfosIndexDivisor()).thenReturn(1);
      when(searchIndex.getMergeFactor()).thenReturn(mergeFactor);
      when(searchIndex.getMinMergeDocs()).thenReturn(2);
      when(searchIndex.getMaxMergeDocs()).thenReturn(SearchIndex.DEFAULT_MAX_MERGE_DOCS);

      IndexerIoModeHandler modeHandler = new IndexerIoModeHandler(mode);
      when(searchIndex.getIndexerIoModeHandler()).thenReturn(modeHandler);
      index = new MultiIndex(searchIndex, mock(IndexingTree.class), modeHandler, new IndexInfos(),
         new DefaultIndexUpdateMonitor())
      {
         @Override
         void waitForTheWriter(Path file) throws IOException
         {
            if (waiting == null)
            {
               super.waitForTheWriter(file);
               return;
            }
            try
            {
               waiting.on(file);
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
      };
      when(searchIndex.getIndex()).thenReturn(index);
   }

   public void add(String uuid) throws IOException
   {
      Document document = new Document();
      document.add(new Field(FieldNames.UUID, uuid, Field.Store.YES, Field.Index.NOT_ANALYZED));
      document.add(new Field(FieldNames.PARENT, "", Field.Store.YES, Field.Index.NOT_ANALYZED));
      // a field of the format indexes have now
      document.add(new Field(FieldNames.LOCAL_NAME, "node", Field.Store.NO, Field.Index.NOT_ANALYZED));
      index.update(Collections.<String> emptyList(), Collections.singletonList(document));
   }

   public void remove(String uuid) throws IOException
   {
      index.update(Collections.singletonList(uuid), Collections.<Document> emptyList());
   }

   /**
    * Opens a reader on the whole index, as a query does.
    */
   public void search(boolean initCaches) throws IOException
   {
      index.getIndexReader(initCaches).release();
   }

   /**
    * Makes an index the list doesn't name, as the one a merge is writing.
    *
    * @return its name
    */
   public String unlistedIndex() throws IOException
   {
      return index.getOrCreateIndex(null).getName();
   }

   @Override
   public void close()
   {
      index.close();
   }

   /**
    * The indexes the list of an index folder names, none when it has no list.
    */
   public static List<String> listed(File folder) throws IOException
   {
      List<String> names = new ArrayList<>();
      File list = new File(folder, "indexes");
      if (!list.exists())
      {
         return names;
      }
      try (DataInputStream in = new DataInputStream(Files.newInputStream(list.toPath())))
      {
         in.readInt();
         for (int i = in.readInt(); i > 0; i--)
         {
            names.add(in.readUTF());
         }
      }
      return names;
   }

   /**
    * The documents of the indexes the list of a folder names. Fails when one of
    * them isn't there, can't be opened or has an error.
    */
   public static Set<String> documents(File folder) throws IOException
   {
      Set<String> documents = new HashSet<>();
      for (String name : listed(folder))
      {
         File indexFolder = new File(folder, name);
         if (!indexFolder.isDirectory())
         {
            throw new AssertionError("The list names " + name + ", which isn't there");
         }
         try (Directory directory = FSDirectory.open(indexFolder))
         {
            if (!new CheckIndex(directory).checkIndex().clean)
            {
               throw new AssertionError("The index " + name + " has errors");
            }
            try (IndexReader reader = IndexReader.open(directory))
            {
               for (int i = 0; i < reader.maxDoc(); i++)
               {
                  if (!reader.isDeleted(i))
                  {
                     documents.add(reader.document(i).get(FieldNames.UUID));
                  }
               }
            }
         }
      }
      return documents;
   }
}
