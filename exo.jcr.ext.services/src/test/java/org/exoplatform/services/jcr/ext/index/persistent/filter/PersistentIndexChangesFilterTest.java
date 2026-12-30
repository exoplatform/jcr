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
package org.exoplatform.services.jcr.ext.index.persistent.filter;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.function.BooleanSupplier;

import junit.framework.TestCase;

import org.mockito.InOrder;
import org.mockito.MockedStatic;

import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.services.jcr.config.QueryHandlerEntry;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingService;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.QueryHandler;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;

public class PersistentIndexChangesFilterTest extends TestCase {

  public void testAnIndexCopiedWithRsyncKeepsTheQueueMarks() {
    assertTrue(PersistentIndexChangesFilter.keepsTheQueueMarks(handler(SearchIndex.INDEX_RECOVERY_RSYNC_STRATEGY)));
    assertTrue(PersistentIndexChangesFilter.keepsTheQueueMarks(handler(SearchIndex.INDEX_RECOVERY_RSYNC_WITH_DELETE_STRATEGY)));
  }

  public void testAnIndexCopiedAfterAFlushTakesTheQueueMarksOfItsMarker() {
    assertFalse(PersistentIndexChangesFilter.keepsTheQueueMarks(handler(SearchIndex.INDEX_RECOVERY_DEFAULT_STRATEGY)));
    assertFalse(PersistentIndexChangesFilter.keepsTheQueueMarks(mock(QueryHandler.class)));
  }

  public void testAnIndexReindexedAsynchronouslyKeepsTheQueueMarks() {
    SearchIndex handler = handler(SearchIndex.INDEX_RECOVERY_DEFAULT_STRATEGY);
    when(handler.isAsyncReindexing()).thenReturn(true);
    assertTrue(PersistentIndexChangesFilter.keepsTheQueueMarks(handler));
  }

  public void testTheIndexIsPreparedForACopyWhileItsRecoveryPreparesOne() {
    IndexRecovery indexRecovery = mock(IndexRecovery.class);
    QueryHandlerContext context = mock(QueryHandlerContext.class);
    when(context.getIndexRecovery()).thenReturn(indexRecovery);
    SearchIndex handler = handler(SearchIndex.INDEX_RECOVERY_DEFAULT_STRATEGY);
    when(handler.getContext()).thenReturn(context);

    BooleanSupplier preparingACopy = PersistentIndexChangesFilter.preparingACopy(handler);

    assertFalse(preparingACopy.getAsBoolean());
    when(indexRecovery.isPreparingACopy()).thenReturn(true);
    assertTrue(preparingACopy.getAsBoolean());
  }

  public void testAnIndexWithNoRecoveryIsNeverPreparedForACopy() {
    SearchIndex handler = handler(SearchIndex.INDEX_RECOVERY_DEFAULT_STRATEGY);
    when(handler.getContext()).thenReturn(mock(QueryHandlerContext.class));

    assertFalse(PersistentIndexChangesFilter.preparingACopy(handler).getAsBoolean());
  }

  public void testAnIndexBehindThePurgeIsRemovedBeforeTheIndexesAreOpened() throws Exception {
    QueryHandler parentHandler = queryHandler(false);
    QueryHandler handler = queryHandler(false);
    JCRIndexingService service = mock(JCRIndexingService.class);

    filter(service, handler, parentHandler);

    InOrder order = inOrder(service, parentHandler, handler);
    order.verify(service).init(eq(handler), any(QueryHandlerEntry.class));
    order.verify(service).replaceIndexBehindThePurge(parentHandler);
    order.verify(service).replaceIndexBehindThePurge(handler);
    order.verify(parentHandler).init();
    order.verify(handler).init();
  }

  public void testAnIndexAlreadyOpenIsNotChecked() throws Exception {
    // The system workspace's index, opened by the first workspace
    QueryHandler parentHandler = queryHandler(true);
    QueryHandler handler = queryHandler(false);
    JCRIndexingService service = mock(JCRIndexingService.class);

    filter(service, handler, parentHandler);

    verify(service, never()).replaceIndexBehindThePurge(parentHandler);
    verify(service).replaceIndexBehindThePurge(handler);
  }

  private static void filter(JCRIndexingService service, QueryHandler handler, QueryHandler parentHandler) throws Exception {
    SearchManager searchManager = mock(SearchManager.class);
    when(searchManager.getWsId()).thenReturn("repository_workspace");
    try (MockedStatic<ExoContainerContext> context = mockStatic(ExoContainerContext.class)) {
      context.when(() -> ExoContainerContext.getService(JCRIndexingService.class)).thenReturn(service);
      new PersistentIndexChangesFilter(searchManager,
                                       mock(SearchManager.class),
                                       mock(QueryHandlerEntry.class),
                                       null,
                                       null,
                                       handler,
                                       parentHandler,
                                       null);
    }
  }

  private static QueryHandler queryHandler(boolean open) {
    QueryHandler handler = mock(QueryHandler.class);
    when(handler.getContext()).thenReturn(mock(QueryHandlerContext.class));
    when(handler.isInitialized()).thenReturn(open);
    return handler;
  }

  private static SearchIndex handler(String strategy) {
    SearchIndex handler = mock(SearchIndex.class);
    when(handler.getIndexRecoveryStrategy()).thenReturn(strategy);
    return handler;
  }
}
