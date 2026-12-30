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
import org.exoplatform.services.jcr.impl.core.query.QueryHandler;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;

public class PersistentIndexChangesFilterSystemIndexTest extends TestCase {

  private static final String SYSTEM_INDEX = "repository_system" + JCRIndexingService.SYSTEM_INDEX_SUFFIX;

  public void testTheSystemIndexIsRegisteredBesideTheWorkspaces() throws Exception {
    JCRIndexingService service = mock(JCRIndexingService.class);
    QueryHandler handler = handler(mock(QueryHandler.class), "/indexes/workspace");
    QueryHandler parentHandler = handler(mock(QueryHandler.class), "/indexes/system");

    filter(service, handler, parentHandler);

    InOrder order = inOrder(service, parentHandler, handler);
    order.verify(parentHandler).init();
    order.verify(handler).init();
    order.verify(service).registerWorkspaceIndex(eq(SYSTEM_INDEX), eq("/indexes/system"), any(BooleanSupplier.class));
    order.verify(service)
         .registerWorkspaceIndex(eq("repository_workspace"), eq("/indexes/workspace"), any(BooleanSupplier.class));
  }

  public void testASystemIndexWhichKeepsTheQueueMarksIsNotRegistered() throws Exception {
    JCRIndexingService service = mock(JCRIndexingService.class);
    QueryHandler handler = handler(mock(QueryHandler.class), "/indexes/workspace");
    SearchIndex parentHandler = mock(SearchIndex.class);
    handler(parentHandler, "/indexes/system");
    when(parentHandler.isAsyncReindexing()).thenReturn(true);

    filter(service, handler, parentHandler);

    verify(service, never()).registerWorkspaceIndex(eq(SYSTEM_INDEX), any(), any(BooleanSupplier.class));
  }

  private static QueryHandler handler(QueryHandler handler, String indexDirectory) {
    QueryHandlerContext context = mock(QueryHandlerContext.class);
    when(context.getIndexDirectory()).thenReturn(indexDirectory);
    when(handler.getContext()).thenReturn(context);
    return handler;
  }

  private static void filter(JCRIndexingService service, QueryHandler handler, QueryHandler parentHandler) throws Exception {
    SearchManager searchManager = mock(SearchManager.class);
    when(searchManager.getWsId()).thenReturn("repository_workspace");
    SearchManager systemSearchManager = mock(SearchManager.class);
    when(systemSearchManager.getWsId()).thenReturn("repository_system");
    try (MockedStatic<ExoContainerContext> context = mockStatic(ExoContainerContext.class)) {
      context.when(() -> ExoContainerContext.getService(JCRIndexingService.class)).thenReturn(service);
      new PersistentIndexChangesFilter(searchManager,
                                       systemSearchManager,
                                       mock(QueryHandlerEntry.class),
                                       null,
                                       null,
                                       handler,
                                       parentHandler,
                                       null);
    }
  }
}
