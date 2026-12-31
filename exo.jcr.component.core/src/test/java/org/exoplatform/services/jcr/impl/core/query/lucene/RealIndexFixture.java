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
import java.io.File;
import java.io.IOException;
import java.util.Collections;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.search.DefaultSimilarity;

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
   public final SearchIndex searchIndex;

   public final MultiIndex index;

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
         new DefaultIndexUpdateMonitor());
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

   @Override
   public void close()
   {
      index.close();
   }
}
