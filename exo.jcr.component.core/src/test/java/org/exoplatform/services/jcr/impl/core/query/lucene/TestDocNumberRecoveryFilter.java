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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.Serializable;
import java.util.concurrent.atomic.AtomicBoolean;

import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.mockito.ArgumentCaptor;

import junit.framework.TestCase;

public class TestDocNumberRecoveryFilter extends TestCase
{
   public void testAnIndexIsKeptWhileTheCoordinatorsIsNotReady() throws Throwable
   {
      RPCService coordinatorService = mock(RPCService.class);
      MultiIndex coordinatorIndex = mock(MultiIndex.class);
      when(coordinatorIndex.numDocs()).thenReturn(3);
      SearchIndex coordinator = searchIndex(coordinatorService, coordinatorIndex);
      new DocNumberRecoveryFilter(coordinator);
      ArgumentCaptor<RemoteCommand> count = ArgumentCaptor.forClass(RemoteCommand.class);
      verify(coordinatorService).registerCommand(count.capture());

      RPCService rpcService = mock(RPCService.class);
      when(rpcService.executeCommandOnCoordinator(any(), eq(30000L), any(Serializable[].class)))
         .thenAnswer(invocation -> count.getValue().execute(new Serializable[0]));
      MultiIndex index = mock(MultiIndex.class);
      when(index.numDocs()).thenReturn(5);
      DocNumberRecoveryFilter filter = new DocNumberRecoveryFilter(searchIndex(rpcService, index));

      assertFalse("An index being built or copied holds a part of its documents", filter.accept());
      verify(coordinatorIndex, org.mockito.Mockito.never()).numDocs();

      when(coordinator.isOnline()).thenReturn(true);
      assertTrue("Another count asks for another index", filter.accept());

      AtomicBoolean online = new AtomicBoolean(true);
      when(coordinator.isOnline()).thenAnswer(invocation -> online.get());
      when(coordinatorIndex.numDocs()).thenAnswer(invocation -> {
         online.set(false);
         return 3;
      });
      assertFalse("An index switched off during the count", filter.accept());
      online.set(true);

      when(coordinatorIndex.numDocs()).thenReturn(0);
      assertFalse("An index not built yet", filter.accept());
   }

   public void testAnIndexIsKeptWhenTheCountOfTheCoordinatorDoesNotCome() throws Exception
   {
      RPCService rpcService = mock(RPCService.class);
      DocNumberRecoveryFilter filter = new DocNumberRecoveryFilter(searchIndex(rpcService, mock(MultiIndex.class)));

      doReturn(5).when(rpcService).executeCommandOnCoordinator(any(), eq(30000L), any(Serializable[].class));
      assertTrue("Another count asks for another index", filter.accept());

      // no answer in time
      doReturn(null).when(rpcService).executeCommandOnCoordinator(any(), eq(30000L), any(Serializable[].class));
      assertFalse(filter.accept());
      when(rpcService.executeCommandOnCoordinator(any(), eq(30000L), any(Serializable[].class)))
         .thenThrow(new RPCException("No answer"));
      assertFalse(filter.accept());
   }

   private static SearchIndex searchIndex(RPCService rpcService, MultiIndex index)
   {
      QueryHandlerContext context = mock(QueryHandlerContext.class);
      when(context.getRPCService()).thenReturn(rpcService);
      SearchIndex searchIndex = mock(SearchIndex.class);
      when(searchIndex.getContext()).thenReturn(context);
      when(searchIndex.getIndex()).thenReturn(index);
      return searchIndex;
   }
}
