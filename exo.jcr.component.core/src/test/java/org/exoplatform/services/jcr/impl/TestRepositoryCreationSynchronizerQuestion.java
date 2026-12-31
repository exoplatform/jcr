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
package org.exoplatform.services.jcr.impl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.Serializable;

import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;

import junit.framework.TestCase;

public class TestRepositoryCreationSynchronizerQuestion extends TestCase
{
   public void testTheQuestionWhetherToWaitHasALimit() throws Exception
   {
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
      ExoContainerContext context = mock(ExoContainerContext.class);
      when(context.getContainer()).thenReturn(mock(ExoContainer.class));

      // Returns as when the coordinator says no, its answer having not come
      new RepositoryCreationSynchronizer(rpcService, context, null).waitForApproval(true);

      verify(rpcService).executeCommandOnCoordinator(any(RemoteCommand.class), eq(300000L), any(Serializable[].class));
   }
}
